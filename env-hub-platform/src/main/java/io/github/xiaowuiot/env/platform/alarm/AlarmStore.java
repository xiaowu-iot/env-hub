package io.github.xiaowuiot.env.platform.alarm;

import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.platform.common.AsyncBatchWriter;
import io.github.xiaowuiot.env.platform.common.DbTimes;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongConsumer;

/**
 * 报警落库：引擎只把快照放进有界队列（从不阻塞），后台虚拟线程按批写（一批一个事务：先插入、再更新、最后关闭）。
 * 同一条报警一批里多次更新只写最后一次。
 * <p>
 * 引擎只写自己负责的列；确认、手动关闭由处置接口直接改库，两边互不覆盖（自动关闭只在没关闭时生效）。
 */
public class AlarmStore implements AutoCloseable {

    private static final int MAX_VALUE = 64;
    private static final int MAX_DETAIL = 255;
    private static final String INSERT = """
            insert into eh_alarm (id, rule_id, rule_name, alarm_type, alarm_level, alarm_key, org_id, site_id, dau_id,
                mn, factor_code, target_name, alarm_value, limit_value, detail, first_at, last_at, hits, status,
                recovered_at, created_at, updated_at)
            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""";
    private static final String UPDATE = """
            update eh_alarm set alarm_level = ?, alarm_value = ?, limit_value = ?, detail = ?, last_at = ?, hits = ?,
                recovered_at = ?, updated_at = ?
            where id = ? and status <> 'CLOSED'""";
    private static final String CLOSE = """
            update eh_alarm set status = 'CLOSED', close_by = ?, close_at = ?, updated_at = ?
            where id = ? and status <> 'CLOSED'""";
    static final String SELECT_OPEN = """
            select id, rule_id, rule_name, alarm_type, alarm_level, alarm_key, org_id, site_id, dau_id, mn, factor_code,
                target_name, alarm_value, limit_value, detail, first_at, last_at, hits, status, recovered_at
            from eh_alarm where status <> 'CLOSED'""";
    /** 自动关闭时记的操作人 */
    static final String SYSTEM = "system";

    enum Kind { INSERT, UPDATE, CLOSE }

    /** 一次写入的快照（不可变，跨线程安全）。 */
    record Row(Kind kind, long id, Long ruleId, String ruleName, String type, int level, String key, Long orgId,
               Long siteId, Long dauId, String mn, String factorCode, String targetName, String value,
               String limitValue, String detail, Instant firstAt, Instant lastAt, int hits, String status,
               Instant recoveredAt, Instant closedAt) {

        static Row of(OpenAlarm a, Kind kind) {
            DeviceRef d = a.getDevice();
            return new Row(kind, a.getId(), a.getRuleId(), a.getRuleName(), a.getType().name(), a.getLevel(),
                    a.getKey(), d.orgId(), d.siteId(), d.dauId(), d.mn().isEmpty() ? null : d.mn(), a.getFactorCode(),
                    cut(a.getTargetName(), 64), cut(a.getValue(), MAX_VALUE), cut(a.getLimitValue(), MAX_VALUE),
                    cut(a.getDetail(), MAX_DETAIL), a.getFirstAt(), a.getLastAt(), a.getHits(), a.getStatus(),
                    a.getRecoveredAt(), a.getClosedAt());
        }
    }

    private final AsyncBatchWriter<Row> writer;
    /** 更新时发现库里已经关闭了的报警 ID 交给谁（引擎） */
    private final AtomicReference<LongConsumer> closedElsewhere = new AtomicReference<>(id -> { });

    public AlarmStore(JdbcTemplate jdbc, TransactionTemplate tx, int capacity) {
        // 写库逻辑是静态方法，只捕获 jdbc、tx 和回调的持有者，构造期间不把没初始化完的 this 交给后台线程
        AtomicReference<LongConsumer> listener = closedElsewhere;
        this.writer = new AsyncBatchWriter<>("alarm", capacity, 200, Duration.ofMillis(100),
                batch -> write(jdbc, tx, batch, listener));
    }

    /** 更新时库里那条已经关闭（别的节点上关的）：回调报警 ID。 */
    public void onClosedElsewhere(LongConsumer listener) {
        closedElsewhere.set(listener);
    }

    public void inserted(OpenAlarm a) {
        a.writtenAt = a.getLastAt();
        writer.offer(Row.of(a, Kind.INSERT));
    }

    public void updated(OpenAlarm a) {
        a.writtenAt = a.getLastAt();
        writer.offer(Row.of(a, Kind.UPDATE));
    }

    public void closed(OpenAlarm a) {
        writer.offer(Row.of(a, Kind.CLOSE));
    }

    /** 队列里还没写的条数（测试等落库用）。 */
    public int pending() {
        return writer.pending();
    }

    public long dropped() {
        return writer.dropped();
    }

    private static void write(JdbcTemplate jdbc, TransactionTemplate tx, List<Row> batch,
                              AtomicReference<LongConsumer> closedElsewhere) {
        List<Long> gone = new ArrayList<>();
        List<Row> inserts = new ArrayList<>();
        Map<Long, Row> updates = new LinkedHashMap<>();
        List<Row> closes = new ArrayList<>();
        for (Row r : batch) {
            switch (r.kind()) {
                case INSERT -> inserts.add(r);
                case UPDATE -> updates.put(r.id(), r);
                case CLOSE -> closes.add(r);
            }
        }
        Instant now = Instant.now();
        tx.executeWithoutResult(status -> {
            if (!inserts.isEmpty()) {
                jdbc.batchUpdate(INSERT, setter(inserts, (ps, r) -> bindInsert(ps, r, now)));
            }
            if (!updates.isEmpty()) {
                List<Row> rows = List.copyOf(updates.values());
                int[] counts = jdbc.batchUpdate(UPDATE, setter(rows, (ps, r) -> bindUpdate(ps, r, now)));
                for (int i = 0; i < counts.length && i < rows.size(); i++) {
                    if (counts[i] == 0) {
                        // 库里已经关闭了（处置接口在别的节点上关的）：不改它，让引擎把内存里这条拿掉
                        gone.add(rows.get(i).id());
                    }
                }
            }
            if (!closes.isEmpty()) {
                jdbc.batchUpdate(CLOSE, setter(closes, (ps, r) -> {
                    ps.setString(1, SYSTEM);
                    ps.setObject(2, DbTimes.toDb(r.closedAt() != null ? r.closedAt() : now));
                    ps.setObject(3, DbTimes.toDb(now));
                    ps.setLong(4, r.id());
                }));
            }
        });
        for (Long id : gone) {
            try {
                closedElsewhere.get().accept(id);
            } catch (RuntimeException e) {
                // 回调出错不影响写库线程
            }
        }
    }

    @FunctionalInterface
    private interface RowBinder<T> {
        void setValues(PreparedStatement ps, T row) throws SQLException;
    }

    private static <T> BatchPreparedStatementSetter setter(List<T> rows, RowBinder<T> binder) {
        return new BatchPreparedStatementSetter() {
            @Override
            public void setValues(PreparedStatement ps, int i) throws SQLException {
                binder.setValues(ps, rows.get(i));
            }

            @Override
            public int getBatchSize() {
                return rows.size();
            }
        };
    }

    private static void bindInsert(PreparedStatement ps, Row r, Instant now) throws SQLException {
        int i = 1;
        ps.setLong(i++, r.id());
        setLong(ps, i++, r.ruleId());
        ps.setString(i++, cut(r.ruleName(), 64));
        ps.setString(i++, r.type());
        ps.setInt(i++, r.level());
        ps.setString(i++, cut(r.key(), 128));
        setLong(ps, i++, r.orgId());
        setLong(ps, i++, r.siteId());
        setLong(ps, i++, r.dauId());
        ps.setString(i++, r.mn());
        ps.setString(i++, r.factorCode());
        ps.setString(i++, r.targetName());
        ps.setString(i++, r.value());
        ps.setString(i++, r.limitValue());
        ps.setString(i++, r.detail());
        ps.setObject(i++, DbTimes.toDb(r.firstAt()));
        ps.setObject(i++, DbTimes.toDb(r.lastAt()));
        ps.setInt(i++, r.hits());
        ps.setString(i++, r.status());
        ps.setObject(i++, DbTimes.toDb(r.recoveredAt()));
        ps.setObject(i++, DbTimes.toDb(now));
        ps.setObject(i, DbTimes.toDb(now));
    }

    private static void bindUpdate(PreparedStatement ps, Row r, Instant now) throws SQLException {
        int i = 1;
        ps.setInt(i++, r.level());
        ps.setString(i++, r.value());
        ps.setString(i++, r.limitValue());
        ps.setString(i++, r.detail());
        ps.setObject(i++, DbTimes.toDb(r.lastAt()));
        ps.setInt(i++, r.hits());
        ps.setObject(i++, DbTimes.toDb(r.recoveredAt()));
        ps.setObject(i++, DbTimes.toDb(now));
        ps.setLong(i, r.id());
    }

    private static void setLong(PreparedStatement ps, int i, Long v) throws SQLException {
        if (v == null) {
            ps.setNull(i, Types.BIGINT);
        } else {
            ps.setLong(i, v);
        }
    }

    static String cut(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }

    /** 关闭后重新开始接收（引擎停止后又启动时）；没关闭时什么都不做。 */
    public void reopen() {
        writer.reopen();
    }

    /** 在接收写入（没关闭，或者关闭后又重新打开了）。 */
    public boolean isOpen() {
        return writer.isOpen();
    }

    /** 停止接收，把队列里剩下的写完。 */
    @Override
    public void close() {
        writer.close();
    }
}
