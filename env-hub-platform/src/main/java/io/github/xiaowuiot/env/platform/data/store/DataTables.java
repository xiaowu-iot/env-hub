package io.github.xiaowuiot.env.platform.data.store;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 分表的监测数据表：实时数据按月（{@code eh_rtd_yyyyMM}）、分钟数据按月（{@code eh_stat_minute_yyyyMM}）、
 * 小时数据按年（{@code eh_stat_hour_yyyy}），日数据一张表（{@code eh_stat_day}，Flyway 建）。
 * <p>
 * 分表按数据时间（UTC）归属。表在第一次写入时用 {@code CREATE TABLE IF NOT EXISTS} 建，建过的记在内存里；
 * DDL 按数据库方言（H2 / MySQL）生成。查询跨月 / 跨年时由调用方按 {@link #tablesBetween} 拿到实际存在的表逐张查。
 */
@Slf4j
public class DataTables {

    /** 统计数据的周期，决定用哪张表。 */
    public enum Kind {
        RTD("eh_rtd_", "yyyyMM"),
        MINUTE("eh_stat_minute_", "yyyyMM"),
        HOUR("eh_stat_hour_", "yyyy"),
        DAY("eh_stat_day", null);

        final String prefix;
        final DateTimeFormatter suffix;

        Kind(String prefix, String pattern) {
            this.prefix = prefix;
            this.suffix = pattern == null ? null : DateTimeFormatter.ofPattern(pattern, Locale.ROOT);
        }

        public boolean partitioned() {
            return suffix != null;
        }

        boolean monthly() {
            return this == RTD || this == MINUTE;
        }
    }

    public enum Dialect {
        H2, MYSQL
    }

    /** 分表时间的绝对范围（2000 年之前、2100 年之后不会有监测数据） */
    public static final Instant EARLIEST = Instant.parse("2000-01-01T00:00:00Z");
    public static final Instant LATEST = Instant.parse("2100-01-01T00:00:00Z");

    private final JdbcTemplate jdbc;
    private final Dialect dialect;
    /** 确认存在的表（建过的、查到的），只增不减；删表时移除 */
    private final Set<String> existing = ConcurrentHashMap.newKeySet();
    /** 数据时间的合理窗口：[现在 - pastDays, 现在 + futureDays]，窗口外的数据不入库、不建表；clock 为空表示不限 */
    private final Clock clock;
    private final int pastDays;
    private final int futureDays;
    private final AtomicLong rejected = new AtomicLong();
    private volatile long lastWarnAt;

    public DataTables(JdbcTemplate jdbc) {
        this(jdbc, null, 0, 0);
    }

    /**
     * @param pastDays   早于现在多少天的数据不入库（0 表示不限）
     * @param futureDays 晚于现在多少天的数据不入库（0 表示不限）
     */
    public DataTables(JdbcTemplate jdbc, Clock clock, int pastDays, int futureDays) {
        this.jdbc = jdbc;
        this.dialect = detect(jdbc);
        this.clock = clock;
        this.pastDays = pastDays;
        this.futureDays = futureDays;
        existing.add(Kind.DAY.prefix);
    }

    /**
     * 数据时间在不在合理窗口内。现场机时钟出错（掉电后 RTC 复位、跳到未来）时上报的时间不可信：
     * 未来时间的分表永远到不了保留期，乱跳的时钟能建出上万张表。
     */
    public boolean accepts(Instant dataTime) {
        if (dataTime == null || dataTime.isBefore(EARLIEST) || !dataTime.isBefore(LATEST)) {
            return false;
        }
        if (clock == null) {
            return true;
        }
        Instant now = clock.instant();
        return (pastDays <= 0 || !dataTime.isBefore(now.minus(Duration.ofDays(pastDays))))
                && (futureDays <= 0 || !dataTime.isAfter(now.plus(Duration.ofDays(futureDays))));
    }

    /** 因数据时间不合理没入库的行数（平台启动以来）。 */
    public long rejected() {
        return rejected.get();
    }

    /** 记一行因时间不合理没入库（日志一分钟最多打一条）。 */
    void reject(Kind kind, long dauId, Instant dataTime) {
        rejected.incrementAndGet();
        long now = System.currentTimeMillis();
        if (now - lastWarnAt > 60_000) {
            lastWarnAt = now;
            log.warn("数采仪 {} 的{}数据时间 {} 不在合理范围内，不入库（累计 {} 行）", dauId, kind, dataTime,
                    rejected.get());
        }
    }

    public Dialect dialect() {
        return dialect;
    }

    private static Dialect detect(JdbcTemplate jdbc) {
        String product = jdbc.execute((Connection c) -> c.getMetaData().getDatabaseProductName());
        return product != null && product.toLowerCase(Locale.ROOT).contains("h2") ? Dialect.H2 : Dialect.MYSQL;
    }

    /** 数据时间所在的表名。 */
    public static String name(Kind kind, Instant dataTime) {
        if (!kind.partitioned()) {
            return kind.prefix;
        }
        return kind.prefix + kind.suffix.format(dataTime.atZone(ZoneOffset.UTC));
    }

    /** 写入前调用：表不存在就建。数据时间不在合理窗口内时不建表，返回空（调用方跳过这一行）。 */
    public String ensure(Kind kind, Instant dataTime) {
        if (!accepts(dataTime)) {
            return null;
        }
        String table = name(kind, dataTime);
        if (existing.contains(table)) {
            return table;
        }
        synchronized (this) {
            if (!existing.contains(table)) {
                for (String sql : ddl(kind, table, dialect)) {
                    jdbc.execute(sql);
                }
                existing.add(table);
                log.info("建监测数据表 {}", table);
            }
        }
        return table;
    }

    /**
     * 时间段 [from, to] 涉及的、实际存在的表，按时间从早到晚。不存在的表跳过（那个月没有数据）。
     * 只在 [{@link #EARLIEST}, {@link #LATEST}) 内找：分表不会落在这之外，逐月拼表名的循环最多一千多步。
     */
    public List<String> tablesBetween(Kind kind, Instant from, Instant to) {
        if (!kind.partitioned()) {
            return List.of(kind.prefix);
        }
        if (to.isBefore(from) || to.isBefore(EARLIEST) || !from.isBefore(LATEST)) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        ZonedDateTime t = start(kind, from.isBefore(EARLIEST) ? EARLIEST : from);
        ZonedDateTime last = start(kind, to.isBefore(LATEST) ? to : LATEST.minusMillis(1));
        Set<String> present = null;
        while (!t.isAfter(last)) {
            String table = kind.prefix + kind.suffix.format(t);
            if (existing.contains(table)) {
                out.add(table);
            } else {
                if (present == null) {
                    present = list(kind);
                }
                if (present.contains(table)) {
                    existing.add(table);
                    out.add(table);
                }
            }
            t = kind.monthly() ? t.plusMonths(1) : t.plusYears(1);
        }
        return out;
    }

    private static ZonedDateTime start(Kind kind, Instant at) {
        ZonedDateTime z = at.atZone(ZoneOffset.UTC);
        return kind.monthly() ? YearMonth.from(z).atDay(1).atStartOfDay(ZoneOffset.UTC)
                : z.withDayOfYear(1).toLocalDate().atStartOfDay(ZoneOffset.UTC);
    }

    /** 某类分表现在有哪些（小写表名，按名字排序即按时间排序）。 */
    public Set<String> list(Kind kind) {
        Set<String> out = new TreeSet<>();
        int len = kind.prefix.length() + (kind.monthly() ? 6 : 4);
        jdbc.execute((Connection c) -> {
            DatabaseMetaData md = c.getMetaData();
            for (String pattern : new String[]{kind.prefix + "%", kind.prefix.toUpperCase(Locale.ROOT) + "%"}) {
                try (ResultSet rs = md.getTables(c.getCatalog(), null, pattern, new String[]{"TABLE"})) {
                    while (rs.next()) {
                        String n = rs.getString("TABLE_NAME").toLowerCase(Locale.ROOT);
                        if (n.length() == len && n.substring(kind.prefix.length()).chars().allMatch(Character::isDigit)) {
                            out.add(n);
                        }
                    }
                }
            }
            return null;
        });
        return out;
    }

    /** 表名后缀对应的时段结束时间（不含）：按月的是下月 1 日，按年的是次年 1 月 1 日（UTC）。 */
    public static Instant periodEnd(Kind kind, String table) {
        String s = table.substring(kind.prefix.length());
        if (kind.monthly()) {
            YearMonth ym = YearMonth.of(Integer.parseInt(s.substring(0, 4)), Integer.parseInt(s.substring(4, 6)));
            return ym.plusMonths(1).atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        }
        return ZonedDateTime.of(Integer.parseInt(s) + 1, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC).toInstant();
    }

    /** 删一张分表（保留期满）。 */
    public void drop(String table) {
        jdbc.execute("DROP TABLE IF EXISTS " + table);
        existing.remove(table);
    }

    /** 两种方言的建表语句：MySQL 把索引写在表定义里（它没有 CREATE INDEX IF NOT EXISTS），H2 单独建索引。 */
    public static List<String> ddl(Kind kind, String table, Dialect dialect) {
        String columns;
        List<String[]> indexes = new ArrayList<>();
        if (kind == Kind.RTD) {
            columns = """
                    id           BIGINT         NOT NULL PRIMARY KEY,
                    dau_id       BIGINT         NOT NULL,
                    site_id      BIGINT,
                    data_time    DATETIME(3)    NOT NULL,
                    received_at  DATETIME(3)    NOT NULL,
                    refill       BOOLEAN        NOT NULL DEFAULT FALSE,
                    data_json    TEXT           NOT NULL,
                    flag_summary VARCHAR(255),
                    CONSTRAINT uk_%s UNIQUE (dau_id, data_time)""".formatted(table);
            indexes.add(new String[]{"idx_" + table + "_site", "site_id, data_time"});
        } else {
            columns = """
                    dau_id          BIGINT         NOT NULL,
                    site_id         BIGINT,
                    factor_code     VARCHAR(16)    NOT NULL,
                    data_time       DATETIME(3)    NOT NULL,
                    v_min           DECIMAL(18,6),
                    v_avg           DECIMAL(18,6),
                    v_max           DECIMAL(18,6),
                    v_cou           DECIMAL(18,6),
                    zs_min          DECIMAL(18,6),
                    zs_avg          DECIMAL(18,6),
                    zs_max          DECIMAL(18,6),
                    ext             TEXT,
                    flag            VARCHAR(3),
                    eflag           VARCHAR(3),
                    refill          BOOLEAN        NOT NULL DEFAULT FALSE,
                    source          VARCHAR(8)     NOT NULL,
                    command_id      BIGINT,
                    revision_count  INT            NOT NULL DEFAULT 0,
                    received_at     DATETIME(3)    NOT NULL,
                    updated_at      DATETIME(3)    NOT NULL,
                    PRIMARY KEY (dau_id, factor_code, data_time)""";
            indexes.add(new String[]{"idx_" + table + "_dau", "dau_id, data_time"});
            indexes.add(new String[]{"idx_" + table + "_site", "site_id, data_time"});
        }
        List<String> out = new ArrayList<>();
        if (dialect == Dialect.MYSQL) {
            StringBuilder sb = new StringBuilder("CREATE TABLE IF NOT EXISTS ").append(table).append(" (\n")
                    .append(columns);
            for (String[] idx : indexes) {
                sb.append(",\n    KEY ").append(idx[0]).append(" (").append(idx[1]).append(')');
            }
            out.add(sb.append("\n) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4").toString());
        } else {
            out.add("CREATE TABLE IF NOT EXISTS " + table + " (\n" + columns + "\n)");
            for (String[] idx : indexes) {
                out.add("CREATE INDEX IF NOT EXISTS " + idx[0] + " ON " + table + " (" + idx[1] + ")");
            }
        }
        return out;
    }
}
