package io.github.xiaowuiot.env.platform.data.store;

import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.platform.common.DbTimes;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;

/**
 * 一条报文存一行、因子放 JSON 的数据：实时数据（按月分表）和其他数据（{@code eh_other_data}，按 CN 区分）。
 * <p>
 * 同一数采仪（其他数据再加 CN）、同一 DataTime 只有一行：分包到达、补传重发时把因子合并进已有的行，后到的字段覆盖先到的。
 * 只在一个写入线程里调用。
 */
public class RecordStore {

    static final TypeReference<LinkedHashMap<String, Map<String, String>>> VALUES = new TypeReference<>() {
    };
    private static final int CHUNK = 200;

    /**
     * 一行数据。
     *
     * @param cn 其他数据的 CN；实时数据为空
     */
    public record Row(long dauId, Long siteId, String cn, Instant dataTime, Instant receivedAt, boolean refill,
                      Map<String, Map<String, String>> values) {
    }

    private final JdbcTemplate jdbc;
    private final DataTables tables;
    private final TransactionTemplate tx;
    private final JsonMapper json;

    public RecordStore(JdbcTemplate jdbc, DataTables tables, TransactionTemplate tx, JsonMapper json) {
        this.jdbc = jdbc;
        this.tables = tables;
        this.tx = tx;
        this.json = json;
    }

    public void writeRtd(List<Row> rows) {
        Map<String, List<Row>> byTable = new LinkedHashMap<>();
        for (Row r : rows) {
            String table = tables.ensure(DataTables.Kind.RTD, r.dataTime());
            if (table == null) {
                tables.reject(DataTables.Kind.RTD, r.dauId(), r.dataTime());
                continue;
            }
            byTable.computeIfAbsent(table, k -> new ArrayList<>()).add(r);
        }
        byTable.forEach((table, list) -> chunks(list, chunk -> write(table, chunk, true)));
    }

    public void writeOther(List<Row> rows) {
        chunks(rows, chunk -> write("eh_other_data", chunk, false));
    }

    private void chunks(List<Row> rows, java.util.function.Consumer<List<Row>> each) {
        for (int i = 0; i < rows.size(); i += CHUNK) {
            List<Row> chunk = rows.subList(i, Math.min(rows.size(), i + CHUNK));
            tx.executeWithoutResult(s -> each.accept(chunk));
        }
    }

    /** 已有的行：键 → [id, 合并后的值]。 */
    private void write(String table, List<Row> chunk, boolean rtd) {
        Set<Long> daus = new LinkedHashSet<>();
        Set<Instant> times = new LinkedHashSet<>();
        for (Row r : chunk) {
            daus.add(r.dauId());
            times.add(r.dataTime());
        }
        List<Object> args = new ArrayList<>(daus);
        times.forEach(t -> args.add(DbTimes.toDb(t)));
        Map<String, Existing> current = new LinkedHashMap<>();
        jdbc.query("select id, dau_id, " + (rtd ? "" : "cn, ") + "data_time, data_json from " + table
                + " where dau_id in (" + StatStore.marks(daus.size()) + ") and data_time in ("
                + StatStore.marks(times.size()) + ")", rs -> {
            String key = key(rs.getLong("dau_id"), rtd ? null : rs.getString("cn"), DbTimes.get(rs, "data_time"));
            current.put(key, new Existing(rs.getLong("id"), parse(rs.getString("data_json")), false));
        }, args.toArray());
        Map<String, Row> latest = new LinkedHashMap<>();
        for (Row r : chunk) {
            String key = key(r.dauId(), r.cn(), r.dataTime());
            Existing e = current.get(key);
            if (e == null) {
                current.put(key, new Existing(Ids.next(), new LinkedHashMap<>(r.values()), true));
            } else {
                r.values().forEach((code, fields) -> e.values.merge(code, fields, (a, b) -> {
                    Map<String, String> m = new LinkedHashMap<>(a);
                    m.putAll(b);
                    return m;
                }));
                e.changed = true;
            }
            latest.put(key, r);
        }
        List<Object[]> inserts = new ArrayList<>();
        List<Object[]> updates = new ArrayList<>();
        latest.forEach((key, r) -> {
            Existing e = current.get(key);
            String data = json.writeValueAsString(e.values);
            if (e.fresh) {
                inserts.add(rtd
                        ? new Object[]{e.id, r.dauId(), r.siteId(), DbTimes.toDb(r.dataTime()),
                        DbTimes.toDb(r.receivedAt()), r.refill(), data, flagSummary(e.values)}
                        : new Object[]{e.id, r.dauId(), r.siteId(), r.cn(), DbTimes.toDb(r.dataTime()),
                        DbTimes.toDb(r.receivedAt()), r.refill(), data});
            } else if (e.changed) {
                updates.add(rtd ? new Object[]{data, flagSummary(e.values), DbTimes.toDb(r.receivedAt()), r.refill(),
                        e.id} : new Object[]{data, DbTimes.toDb(r.receivedAt()), r.refill(), e.id});
            }
        });
        if (!inserts.isEmpty()) {
            jdbc.batchUpdate(rtd
                    ? "insert into " + table + " (id, dau_id, site_id, data_time, received_at, refill, data_json, "
                    + "flag_summary) values (?, ?, ?, ?, ?, ?, ?, ?)"
                    : "insert into " + table + " (id, dau_id, site_id, cn, data_time, received_at, refill, data_json) "
                    + "values (?, ?, ?, ?, ?, ?, ?, ?)", inserts);
        }
        if (!updates.isEmpty()) {
            jdbc.batchUpdate(rtd
                    ? "update " + table + " set data_json = ?, flag_summary = ?, received_at = ?, refill = ? where id = ?"
                    : "update " + table + " set data_json = ?, received_at = ?, refill = ? where id = ?", updates);
        }
    }

    private static final class Existing {
        final long id;
        final Map<String, Map<String, String>> values;
        final boolean fresh;
        boolean changed;

        Existing(long id, Map<String, Map<String, String>> values, boolean fresh) {
            this.id = id;
            this.values = values;
            this.fresh = fresh;
        }
    }

    public Map<String, Map<String, String>> parse(String data) {
        if (data == null || data.isBlank()) {
            return new LinkedHashMap<>();
        }
        return json.readValue(data, VALUES);
    }

    /** 有非 N 标记的因子，逗号分隔，最长 255 个字符。 */
    static String flagSummary(Map<String, Map<String, String>> values) {
        StringJoiner j = new StringJoiner(",");
        values.forEach((code, fields) -> {
            String flag = fields.get("Flag");
            if (flag != null && !flag.isBlank() && !"N".equals(flag)) {
                j.add(code);
            }
        });
        String s = j.toString();
        if (s.isEmpty()) {
            return null;
        }
        return s.length() <= 255 ? s : s.substring(0, 255);
    }

    private static String key(long dauId, String cn, Instant time) {
        return dauId + "|" + cn + "|" + time.toEpochMilli();
    }
}
