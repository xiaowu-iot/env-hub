package io.github.xiaowuiot.env.integration.forward;

import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.integration.forward.ForwardTypes.DataType;
import io.github.xiaowuiot.env.integration.forward.ForwardTypes.Status;
import io.github.xiaowuiot.env.platform.common.DbTimes;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 转发队列 {@code eh_forward_outbox} 的读写。量大（每台数采仪每条数据一行），用 JDBC 直接写，不走 JPA。
 * <p>
 * 状态流转：
 * <pre>
 * PENDING ──发出──▶ SENT ──收到 9014──▶ ACKED
 *    ▲                │ 不等应答：到此为止
 *    │ 断线           │ 等 9014 超时（原样重发几次仍没有）
 *    └──── FAILED ◀───┘ ──失败轮数到上限──▶ DEAD（可手动重发）
 * </pre>
 */
public class OutboxStore {

    private static final int MAX_ERROR = 255;
    private static final String COLUMNS = "id, target_id, binding_id, dau_id, mn, upstream_mn, cn, data_type, data_time, "
            + "frame, device_encrypted, refill, status, attempts, next_at, last_error, qn, sent_at, acked_at, created_at";

    private final JdbcTemplate jdbc;

    public OutboxStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 一条记录。
     *
     * @param frame           待发的数据段明文，访问密码是 ******
     * @param deviceEncrypted 原样透传时设备发来的是密文，发送时重新加密
     * @param refill          补发：目标为 2025 时带 RF=1、用新 QN
     */
    public record Row(long id, long targetId, long bindingId, long dauId, String mn, String upstreamMn, String cn,
                      DataType dataType, Instant dataTime, String frame, boolean deviceEncrypted, boolean refill,
                      Status status, int attempts, Instant nextAt, String lastError, String qn, Instant sentAt,
                      Instant ackedAt, Instant createdAt) {

        /** 新进队的一条。 */
        public static Row pending(long targetId, long bindingId, long dauId, String mn, String upstreamMn, String cn,
                                  DataType type, Instant dataTime, String frame, boolean deviceEncrypted,
                                  boolean refill, Instant now) {
            return new Row(Ids.next(), targetId, bindingId, dauId, mn, upstreamMn, cn, type, dataTime, frame,
                    deviceEncrypted, refill, Status.PENDING, 0, now, null, null, null, null, now);
        }
    }

    private static final RowMapper<Row> MAPPER = (rs, i) -> new Row(rs.getLong("id"), rs.getLong("target_id"),
            rs.getLong("binding_id"), rs.getLong("dau_id"), rs.getString("mn"), rs.getString("upstream_mn"),
            rs.getString("cn"), DataType.valueOf(rs.getString("data_type")), DbTimes.get(rs, "data_time"),
            rs.getString("frame"), rs.getBoolean("device_encrypted"), rs.getBoolean("refill"),
            Status.valueOf(rs.getString("status")), rs.getInt("attempts"), DbTimes.get(rs, "next_at"),
            rs.getString("last_error"), rs.getString("qn"), DbTimes.get(rs, "sent_at"), DbTimes.get(rs, "acked_at"),
            DbTimes.get(rs, "created_at"));

    public void insert(List<Row> rows) {
        if (rows.isEmpty()) {
            return;
        }
        List<Object[]> args = new ArrayList<>(rows.size());
        for (Row r : rows) {
            args.add(new Object[]{r.id(), r.targetId(), r.bindingId(), r.dauId(), r.mn(), r.upstreamMn(), r.cn(),
                    r.dataType().name(), DbTimes.toDb(r.dataTime()), r.frame(), r.deviceEncrypted(), r.refill(),
                    r.status().name(), r.attempts(), DbTimes.toDb(r.nextAt()), r.lastError(), r.qn(),
                    DbTimes.toDb(r.sentAt()), DbTimes.toDb(r.ackedAt()), DbTimes.toDb(r.createdAt()),
                    DbTimes.toDb(r.createdAt())});
        }
        jdbc.batchUpdate("insert into eh_forward_outbox (" + COLUMNS + ", updated_at) values "
                + "(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", args);
    }

    /** 一台数采仪（一条绑定）到期该发的记录，按数据时间先后。 */
    public List<Row> due(long bindingId, Instant now, int limit) {
        return jdbc.query("select " + COLUMNS + " from eh_forward_outbox where binding_id = ? and status in "
                        + "('PENDING', 'FAILED') and next_at <= ? order by data_time, id limit ?", MAPPER, bindingId,
                DbTimes.toDb(now), limit);
    }

    /** 这条绑定下一条到期的时间，没有积压返回空。 */
    public Optional<Instant> nextDue(long bindingId) {
        List<Instant> l = jdbc.query("select min(next_at) t from eh_forward_outbox where binding_id = ? and status in "
                + "('PENDING', 'FAILED')", (rs, i) -> DbTimes.get(rs, "t"), bindingId);
        return l.isEmpty() || l.getFirst() == null ? Optional.empty() : Optional.of(l.getFirst());
    }

    public Optional<Row> find(long id) {
        List<Row> l = jdbc.query("select " + COLUMNS + " from eh_forward_outbox where id = ?", MAPPER, id);
        return l.stream().findFirst();
    }

    /** 不等应答的写出去了：到此完成。 */
    public void markSent(long id, String qn, int attempts, Instant at) {
        jdbc.update("update eh_forward_outbox set status = 'SENT', qn = ?, attempts = ?, sent_at = ?, last_error = null, "
                + "updated_at = ? where id = ?", qn, attempts, DbTimes.toDb(at), DbTimes.toDb(at), id);
    }

    /**
     * 等应答的写出去了、还在等 9014：状态不变（进程这时退出的话，重启后照常重发，宁可重复不丢），只记 QN 和次数。
     */
    public void markInFlight(long id, String qn, int attempts, Instant at) {
        jdbc.update("update eh_forward_outbox set qn = ?, attempts = ?, sent_at = ?, updated_at = ? where id = ?", qn,
                attempts, DbTimes.toDb(at), DbTimes.toDb(at), id);
    }

    public void markAcked(long id, Instant at) {
        jdbc.update("update eh_forward_outbox set status = 'ACKED', acked_at = ?, last_error = null, updated_at = ? "
                + "where id = ?", DbTimes.toDb(at), DbTimes.toDb(at), id);
    }

    /** 一轮失败：到时间再试，或者进死信。 */
    public void markFailed(long id, int attempts, boolean dead, Instant nextAt, String error, Instant now) {
        jdbc.update("update eh_forward_outbox set status = ?, attempts = ?, next_at = ?, last_error = ?, updated_at = ? "
                        + "where id = ?", dead ? Status.DEAD.name() : Status.FAILED.name(), attempts,
                DbTimes.toDb(nextAt), cut(error), DbTimes.toDb(now), id);
    }

    /** 链路断了、这一轮没发完：放回积压，不算失败次数，恢复后按补发处理。 */
    public void requeue(long id, String error, Instant now) {
        jdbc.update("update eh_forward_outbox set status = 'PENDING', refill = ?, next_at = ?, last_error = ?, "
                + "updated_at = ? where id = ?", true, DbTimes.toDb(now), cut(error), DbTimes.toDb(now), id);
    }

    /** 手动重发：失败轮数清零，按补发处理。 */
    public boolean retry(long id, Instant now) {
        return jdbc.update("update eh_forward_outbox set status = 'PENDING', attempts = 0, refill = ?, next_at = ?, "
                + "last_error = null, updated_at = ? where id = ?", true, DbTimes.toDb(now), DbTimes.toDb(now), id) > 0;
    }

    /** 各上级平台的计数。 */
    public record Counts(long backlog, long sentToday, long failedToday, Instant lastSuccessAt) {
        static final Counts ZERO = new Counts(0, 0, 0, null);
    }

    public Map<Long, Counts> counts(Instant todayStart) {
        Map<Long, long[]> n = new HashMap<>();
        Map<Long, Instant> last = new HashMap<>();
        jdbc.query("select target_id, status, count(*) n from eh_forward_outbox where status in ('PENDING', 'FAILED') "
                + "group by target_id, status", rs -> {
            n.computeIfAbsent(rs.getLong("target_id"), k -> new long[3])[0] += rs.getLong("n");
        });
        jdbc.query("select target_id, count(*) n, max(sent_at) t from eh_forward_outbox where status in ('SENT', 'ACKED') "
                + "and sent_at >= ? group by target_id", rs -> {
            long id = rs.getLong("target_id");
            n.computeIfAbsent(id, k -> new long[3])[1] += rs.getLong("n");
            last.put(id, DbTimes.get(rs, "t"));
        }, DbTimes.toDb(todayStart));
        jdbc.query("select target_id, count(*) n from eh_forward_outbox where status in ('FAILED', 'DEAD') "
                + "and updated_at >= ? group by target_id", rs -> {
            n.computeIfAbsent(rs.getLong("target_id"), k -> new long[3])[2] += rs.getLong("n");
        }, DbTimes.toDb(todayStart));
        Map<Long, Counts> out = new HashMap<>();
        n.forEach((id, v) -> out.put(id, new Counts(v[0], v[1], v[2], last.get(id))));
        return out;
    }

    /** 今天以前最后一次成功（今天还没有成功时显示用）。 */
    public Instant lastSuccess(long targetId) {
        List<Instant> l = jdbc.query("select max(sent_at) t from eh_forward_outbox where target_id = ? and status in "
                + "('SENT', 'ACKED')", (rs, i) -> DbTimes.get(rs, "t"), targetId);
        return l.isEmpty() ? null : l.getFirst();
    }

    public long backlog(long targetId) {
        Long n = jdbc.queryForObject("select count(*) from eh_forward_outbox where target_id = ? and status in "
                + "('PENDING', 'FAILED')", Long.class, targetId);
        return n == null ? 0 : n;
    }

    /** 积压超过上限：删掉最旧的（按数据时间），返回删了几条。 */
    public int trimBacklog(long targetId, int limit) {
        long backlog = backlog(targetId);
        if (backlog <= limit) {
            return 0;
        }
        long excess = backlog - limit;
        List<Long> ids = jdbc.queryForList("select id from eh_forward_outbox where target_id = ? and status in "
                + "('PENDING', 'FAILED') order by data_time, id limit ?", Long.class, targetId, excess);
        int done = 0;
        for (int i = 0; i < ids.size(); i += 500) {
            List<Long> chunk = ids.subList(i, Math.min(ids.size(), i + 500));
            done += jdbc.update("delete from eh_forward_outbox where id in (" + marks(chunk.size()) + ")",
                    chunk.toArray());
        }
        return done;
    }

    /** 清理过期记录：已发送 / 已确认的、死信，返回删了几条。 */
    public int purge(Instant sentBefore, Instant deadBefore) {
        return jdbc.update("delete from eh_forward_outbox where status in ('SENT', 'ACKED') and updated_at < ?",
                DbTimes.toDb(sentBefore))
                + jdbc.update("delete from eh_forward_outbox where status = 'DEAD' and updated_at < ?",
                DbTimes.toDb(deadBefore));
    }

    /** 上级平台累计丢弃数加 n（直接改列，不动乐观锁版本，免得和后台的编辑冲突）。 */
    public void addDropped(long targetId, int n) {
        jdbc.update("update eh_forward_target set dropped = dropped + ? where id = ?", n, targetId);
    }

    public int deleteByBinding(long bindingId) {
        return jdbc.update("delete from eh_forward_outbox where binding_id = ?", bindingId);
    }

    public int deleteByTarget(long targetId) {
        return jdbc.update("delete from eh_forward_outbox where target_id = ?", targetId);
    }

    static String cut(String s) {
        return s == null || s.length() <= MAX_ERROR ? s : s.substring(0, MAX_ERROR);
    }

    static String marks(int n) {
        return String.join(", ", java.util.Collections.nCopies(n, "?"));
    }
}
