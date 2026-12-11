package io.github.xiaowuiot.env.platform.data.store;

import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.platform.common.DbTimes;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 统计数据的写入：同一数采仪、因子、时段只有一行。重复到达时以后到的为准，被覆盖的旧值写进
 * {@code eh_stat_revision}，主表 revision_count 加一；数值、标记都没变的重复到达什么都不做（幂等）。
 * <p>
 * 只在一个写入线程里调用（读出已有行再决定插入还是更新，不能并发）。
 */
public class StatStore {

    private static final int CHUNK = 200;

    private final JdbcTemplate jdbc;
    private final DataTables tables;
    private final TransactionTemplate tx;

    /** 一批写完的结果：实际插入、修改的行（给完整性重算、补采计数用）。 */
    public record Result(List<StatRow> inserted, List<StatRow> revised) {
    }

    public StatStore(JdbcTemplate jdbc, DataTables tables, TransactionTemplate tx) {
        this.jdbc = jdbc;
        this.tables = tables;
        this.tx = tx;
    }

    public Result write(List<StatRow> rows) {
        Map<String, List<StatRow>> byTable = new LinkedHashMap<>();
        for (StatRow r : rows) {
            String table = tables.ensure(r.period(), r.dataTime());
            if (table == null) {
                tables.reject(r.period(), r.dauId(), r.dataTime());
                continue;
            }
            byTable.computeIfAbsent(table, k -> new ArrayList<>()).add(r);
        }
        List<StatRow> inserted = new ArrayList<>();
        List<StatRow> revised = new ArrayList<>();
        byTable.forEach((table, list) -> {
            for (int i = 0; i < list.size(); i += CHUNK) {
                List<StatRow> chunk = list.subList(i, Math.min(list.size(), i + CHUNK));
                tx.executeWithoutResult(s -> writeChunk(table, chunk, inserted, revised));
            }
        });
        return new Result(inserted, revised);
    }

    private void writeChunk(String table, List<StatRow> chunk, List<StatRow> inserted, List<StatRow> revised) {
        Map<String, StatRow> current = existing(table, chunk);
        Map<String, StatRow> toInsert = new LinkedHashMap<>();
        List<StatRow[]> toUpdate = new ArrayList<>();
        for (StatRow r : chunk) {
            String key = key(r.dauId(), r.factorCode(), r.dataTime());
            StatRow old = current.get(key);
            if (old == null) {
                toInsert.put(key, r);
                current.put(key, r);
                continue;
            }
            if (old.sameData(r)) {
                continue;
            }
            if (toInsert.containsKey(key)) {
                // 同一批里先后到了两次：只插后到的，先到的算一次修改
                toInsert.put(key, r);
                toUpdate.add(new StatRow[]{old, null});
            } else {
                toUpdate.add(new StatRow[]{old, r});
            }
            current.put(key, r);
        }
        if (!toInsert.isEmpty()) {
            insert(table, toInsert.values());
            inserted.addAll(toInsert.values());
        }
        for (StatRow[] pair : toUpdate) {
            StatRow old = pair[0];
            StatRow now = pair[1] != null ? pair[1] : current.get(key(old.dauId(), old.factorCode(), old.dataTime()));
            revision(old, now);
            if (pair[1] != null) {
                update(table, pair[1]);
            } else {
                jdbc.update("update " + table + " set revision_count = revision_count + 1 "
                        + "where dau_id = ? and factor_code = ? and data_time = ?", old.dauId(), old.factorCode(),
                        DbTimes.toDb(old.dataTime()));
            }
            revised.add(now);
        }
    }

    /** 这一批涉及的已有行：按数采仪和时段取出来再在内存里对键。 */
    private Map<String, StatRow> existing(String table, List<StatRow> chunk) {
        Set<Long> daus = new LinkedHashSet<>();
        Set<Instant> times = new LinkedHashSet<>();
        for (StatRow r : chunk) {
            daus.add(r.dauId());
            times.add(r.dataTime());
        }
        List<Object> args = new ArrayList<>(daus);
        times.forEach(t -> args.add(DbTimes.toDb(t)));
        String sql = "select * from " + table + " where dau_id in (" + marks(daus.size()) + ") and data_time in ("
                + marks(times.size()) + ")";
        DataTables.Kind kind = chunk.getFirst().period();
        Map<String, StatRow> out = new LinkedHashMap<>();
        jdbc.query(sql, rs -> {
            StatRow r = read(rs, kind);
            out.put(key(r.dauId(), r.factorCode(), r.dataTime()), r);
        }, args.toArray());
        return out;
    }

    private void insert(String table, java.util.Collection<StatRow> rows) {
        String sql = "insert into " + table + " (dau_id, site_id, factor_code, data_time, v_min, v_avg, v_max, v_cou, "
                + "zs_min, zs_avg, zs_max, ext, flag, eflag, refill, source, command_id, revision_count, received_at, "
                + "updated_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?)";
        List<Object[]> args = new ArrayList<>(rows.size());
        for (StatRow r : rows) {
            BigDecimal[] v = r.values();
            args.add(new Object[]{r.dauId(), r.siteId(), r.factorCode(), DbTimes.toDb(r.dataTime()), v[0], v[1], v[2],
                    v[3], v[4], v[5], v[6], r.ext(), r.flag(), r.eflag(), r.refill(), r.source(), r.commandId(),
                    DbTimes.toDb(r.receivedAt()), DbTimes.toDb(r.receivedAt())});
        }
        jdbc.batchUpdate(sql, args);
    }

    private void update(String table, StatRow r) {
        BigDecimal[] v = r.values();
        jdbc.update("update " + table + " set site_id = ?, v_min = ?, v_avg = ?, v_max = ?, v_cou = ?, zs_min = ?, "
                        + "zs_avg = ?, zs_max = ?, ext = ?, flag = ?, eflag = ?, refill = ?, source = ?, command_id = ?, "
                        + "revision_count = revision_count + 1, received_at = ?, updated_at = ? "
                        + "where dau_id = ? and factor_code = ? and data_time = ?",
                r.siteId(), v[0], v[1], v[2], v[3], v[4], v[5], v[6], r.ext(), r.flag(), r.eflag(), r.refill(),
                r.source(), r.commandId(), DbTimes.toDb(r.receivedAt()), DbTimes.toDb(r.receivedAt()), r.dauId(),
                r.factorCode(), DbTimes.toDb(r.dataTime()));
    }

    private void revision(StatRow old, StatRow now) {
        BigDecimal[] v = old.values();
        jdbc.update("insert into eh_stat_revision (id, period, dau_id, factor_code, data_time, v_min, v_avg, v_max, "
                        + "v_cou, zs_min, zs_avg, zs_max, ext, flag, eflag, refill, source, command_id, received_at, "
                        + "revised_at, new_source, new_command_id) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, "
                        + "?, ?, ?, ?, ?, ?)",
                Ids.next(), old.period().name(), old.dauId(), old.factorCode(), DbTimes.toDb(old.dataTime()), v[0],
                v[1], v[2], v[3], v[4], v[5], v[6], old.ext(), old.flag(), old.eflag(), old.refill(), old.source(),
                old.commandId(), DbTimes.toDb(old.receivedAt()), DbTimes.toDb(now.receivedAt()), now.source(),
                now.commandId());
    }

    /** 读一行（主表或修改历史表，列名相同的部分）。 */
    public static StatRow read(ResultSet rs, DataTables.Kind kind) throws SQLException {
        BigDecimal[] v = new BigDecimal[StatRow.COLUMNS.size()];
        for (int i = 0; i < v.length; i++) {
            v[i] = rs.getBigDecimal(StatRow.COLUMNS.get(i));
        }
        return new StatRow(kind, rs.getLong("dau_id"), siteId(rs), rs.getString("factor_code"),
                DbTimes.get(rs, "data_time"), v, rs.getString("ext"), rs.getString("flag"), rs.getString("eflag"),
                rs.getBoolean("refill"), rs.getString("source"), rs.getObject("command_id", Long.class),
                DbTimes.get(rs, "received_at"));
    }

    private static Long siteId(ResultSet rs) throws SQLException {
        try {
            return rs.getObject("site_id", Long.class);
        } catch (SQLException e) {
            // 修改历史表没有 site_id
            return null;
        }
    }

    static String key(long dauId, String factor, Instant time) {
        return dauId + "|" + factor + "|" + time.toEpochMilli();
    }

    public static String marks(int n) {
        return String.join(", ", Collections.nCopies(n, "?"));
    }
}
