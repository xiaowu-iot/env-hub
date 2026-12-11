package io.github.xiaowuiot.env.platform.data;

import io.github.xiaowuiot.env.platform.common.DbTimes;
import io.github.xiaowuiot.env.platform.data.store.DataTables;
import io.github.xiaowuiot.env.platform.data.store.RecordStore;
import io.github.xiaowuiot.env.platform.data.store.StatRow;
import io.github.xiaowuiot.env.platform.data.store.StatStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 每台数采仪最近一条实时数据和最近一条分钟数据，在内存里：实时数据页、地图每几秒刷一次，不查库。
 * 入库时随事件更新（数据时间更新的才替换，补传的旧数据不会盖掉新的）；某台第一次被查时从库里补
 * （最近两个月的分表），重启后不用等下一条数据。
 */
@Slf4j
public class LatestValues {

    /**
     * @param values 因子 → 字段 → 值（分钟数据的字段是 Min / Avg / Max / Cou / ZsAvg / Flag……）
     */
    public record Snapshot(Instant dataTime, Instant receivedAt, boolean refill,
                           Map<String, Map<String, String>> values) {
    }

    /** @param loaded 是否已经从库里补过 */
    private record Entry(Snapshot rtd, Snapshot minute, boolean loaded) {
    }

    private final Map<Long, Entry> entries = new ConcurrentHashMap<>();
    private final JdbcTemplate jdbc;
    private final DataTables tables;
    private final RecordStore records;
    private final Clock clock;
    /** 数据时间最多比现在晚多久：再晚的（现场机时钟跑到未来）不当最新值，否则之后正常的数据都「更旧」、一直替换不掉 */
    private final Duration futureTolerance;

    public LatestValues(JdbcTemplate jdbc, DataTables tables, RecordStore records, Clock clock) {
        this(jdbc, tables, records, clock, Duration.ofMinutes(10));
    }

    public LatestValues(JdbcTemplate jdbc, DataTables tables, RecordStore records, Clock clock,
                        Duration futureTolerance) {
        this.jdbc = jdbc;
        this.tables = tables;
        this.records = records;
        this.clock = clock;
        this.futureTolerance = futureTolerance;
    }

    /** 入库时调用，不查库（在总线的消费线程上）。 */
    public void putRtd(long dauId, Snapshot s) {
        if (future(s)) {
            return;
        }
        entries.compute(dauId, (id, e) -> e == null ? new Entry(s, null, false)
                : newer(s, e.rtd) ? new Entry(s, e.minute, e.loaded) : e);
    }

    public void putMinute(long dauId, Snapshot s) {
        if (future(s)) {
            return;
        }
        entries.compute(dauId, (id, e) -> e == null ? new Entry(null, s, false)
                : newer(s, e.minute) ? new Entry(e.rtd, s, e.loaded) : e);
    }

    /** 时间晚于现在 + 容差的，或者不在入库窗口内（不会入库）的，不当最新值。 */
    private boolean future(Snapshot s) {
        return s != null && (s.dataTime().isAfter(latestAllowed()) || !tables.accepts(s.dataTime()));
    }

    private Instant latestAllowed() {
        return clock.instant().plus(futureTolerance);
    }

    public Snapshot rtd(long dauId) {
        return entry(dauId).rtd;
    }

    public Snapshot minute(long dauId) {
        return entry(dauId).minute;
    }

    /** 第一次查某台时从库里补，和内存里已有的比，取数据时间新的。 */
    private Entry entry(long dauId) {
        Entry e = entries.get(dauId);
        if (e != null && e.loaded) {
            return e;
        }
        Entry fromDb = load(dauId);
        return entries.merge(dauId, fromDb, (cur, db) -> new Entry(newer(db.rtd, cur.rtd) ? db.rtd : cur.rtd,
                newer(db.minute, cur.minute) ? db.minute : cur.minute, db.loaded));
    }

    /** 数采仪删了。 */
    public void forget(long dauId) {
        entries.remove(dauId);
    }

    private static boolean newer(Snapshot s, Snapshot cur) {
        return s != null && (cur == null || !s.dataTime().isBefore(cur.dataTime()));
    }

    /** 从库里补：本月和上月的分表里最新的一条。 */
    private Entry load(long dauId) {
        try {
            Instant to = latestAllowed();
            Instant from = clock.instant().minus(40, ChronoUnit.DAYS);
            return new Entry(loadRtd(dauId, from, to), loadMinute(dauId, from, to), true);
        } catch (RuntimeException e) {
            log.warn("读取数采仪 {} 的最新数据失败：{}", dauId, e.toString());
            return new Entry(null, null, false);
        }
    }

    private Snapshot loadRtd(long dauId, Instant from, Instant to) {
        List<String> list = tables.tablesBetween(DataTables.Kind.RTD, from, to);
        for (int i = list.size() - 1; i >= 0; i--) {
            List<Snapshot> found = jdbc.query("select data_time, received_at, refill, data_json from " + list.get(i)
                            + " where dau_id = ? and data_time <= ? order by data_time desc limit 1",
                    (rs, n) -> new Snapshot(DbTimes.get(rs, "data_time"), DbTimes.get(rs, "received_at"),
                            rs.getBoolean("refill"), records.parse(rs.getString("data_json"))), dauId,
                    DbTimes.toDb(to));
            if (!found.isEmpty()) {
                return found.getFirst();
            }
        }
        return null;
    }

    private Snapshot loadMinute(long dauId, Instant from, Instant to) {
        List<String> list = tables.tablesBetween(DataTables.Kind.MINUTE, from, to);
        for (int i = list.size() - 1; i >= 0; i--) {
            String table = list.get(i);
            List<StatRow> rows = jdbc.query("select * from " + table + " where dau_id = ? and data_time = (select "
                    + "max(data_time) from " + table + " where dau_id = ? and data_time <= ?)", (rs, n) ->
                    StatStore.read(rs, DataTables.Kind.MINUTE), dauId, dauId, DbTimes.toDb(to));
            if (!rows.isEmpty()) {
                Map<String, Map<String, String>> values = new LinkedHashMap<>();
                Instant received = null;
                boolean refill = false;
                for (StatRow r : rows) {
                    values.put(r.factorCode(), fields(r));
                    received = received == null || r.receivedAt().isAfter(received) ? r.receivedAt() : received;
                    refill |= r.refill();
                }
                return new Snapshot(rows.getFirst().dataTime(), received, refill, values);
            }
        }
        return null;
    }

    /** 库里的一行还原成「字段 → 值」。 */
    static Map<String, String> fields(StatRow r) {
        Map<String, String> out = new LinkedHashMap<>();
        for (int i = 0; i < StatRow.FIELDS.size(); i++) {
            BigDecimal v = r.values()[i];
            if (v != null) {
                out.put(StatRow.FIELDS.get(i), v.stripTrailingZeros().toPlainString());
            }
        }
        if (r.flag() != null) {
            out.put("Flag", r.flag());
        }
        if (r.eflag() != null) {
            out.put("EFlag", r.eflag());
        }
        return out;
    }
}
