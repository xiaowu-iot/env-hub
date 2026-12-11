package io.github.xiaowuiot.env.platform.data;

import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.protocol.hj212.Hj212Factors;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

/**
 * 因子字典的内存副本（{@code eh_factor} 两版 + 自定义），每分钟从库里刷新一次：入库判断未知因子、
 * 查询给名称和单位都用它，不逐条查库。
 */
public class FactorCatalog {

    private static final Duration REFRESH = Duration.ofMinutes(1);

    /** 一个编码在某一版里的名称和单位。 */
    public record Entry(String code, String nameZh, String nameEn, String unit) {

        /** 当前语言的名称。 */
        public String name() {
            return !Messages.isChinese() && nameEn != null && !nameEn.isBlank() ? nameEn : nameZh;
        }
    }

    private final JdbcTemplate jdbc;
    private final Clock clock;
    /** 版本（2017 / 2025）→ 编码 → 条目 */
    private volatile Map<String, Map<String, Entry>> byVersion = Map.of();
    private volatile Instant loadedAt = Instant.EPOCH;

    public FactorCatalog(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    private Map<String, Map<String, Entry>> data() {
        Instant now = clock.instant();
        if (now.isAfter(loadedAt.plus(REFRESH)) || now.isBefore(loadedAt)) {
            reload();
        }
        return byVersion;
    }

    public synchronized void reload() {
        Map<String, Map<String, Entry>> out = new HashMap<>();
        jdbc.query("select std_version, code, name_zh, name_en, unit from eh_factor where enabled = true", rs -> {
            out.computeIfAbsent(rs.getString(1), k -> new HashMap<>()).put(rs.getString(2),
                    new Entry(rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5)));
        });
        byVersion = out;
        loadedAt = clock.instant();
    }

    /**
     * 按数采仪版本查，这一版没有的再查另一版和协议库（带通配位的编码，如 d20105）；都没有返回 null。
     */
    public Entry get(String code, String version) {
        if (code == null) {
            return null;
        }
        Map<String, Map<String, Entry>> d = data();
        String primary = "2025".equals(version) ? "2025" : "2017";
        String secondary = "2025".equals(primary) ? "2017" : "2025";
        Entry e = d.getOrDefault(primary, Map.of()).get(code);
        if (e == null) {
            e = d.getOrDefault(secondary, Map.of()).get(code);
        }
        if (e == null) {
            Hj212Factors.Factor f = Hj212Factors.get(code, DauCatalog.versionCode(version));
            if (f != null) {
                e = new Entry(code, f.name, f.nameEn, f.unit);
            }
        }
        return e;
    }

    /** 字典里有没有这个编码（未知因子按数采仪的 unknown_factor_policy 处理）。 */
    public boolean known(String code, String version) {
        return get(code, version) != null;
    }

    /** 协议库里的版本号，给按版本解释 i 编码用。 */
    static int code(String version) {
        return version == null ? Hj212Packet.VERSION_2017 : DauCatalog.versionCode(version);
    }
}
