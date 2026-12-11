package io.github.xiaowuiot.env.integration.push.outbox;

import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.integration.push.PushMessage;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

/**
 * {@link OutboxStore} 的 JDBC 实现。outbox 是推送故障时的大表（一个目标挂一晚上可能积压几十万条），
 * 用 JdbcTemplate 批量读写，不走 JPA。SQL 同时兼容 H2（MySQL 模式）和 MySQL 8。
 */
public class JdbcOutboxStore implements OutboxStore {

    private static final int ERROR_LENGTH = 500;
    private static final String COLUMNS = "id, target_id, subscription_id, event_type, mn, site_id, "
            + "occurred_at, payload, attempts";

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public JdbcOutboxStore(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public void save(List<Entry> entries) {
        if (entries.isEmpty()) {
            return;
        }
        LocalDateTime now = ts(clock.instant());
        batch("INSERT INTO eh_push_outbox (" + COLUMNS + ", status, next_attempt_at, last_error, "
                        + "created_at, updated_at, version) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0)",
                entries, (ps, e) -> {
                    PushMessage m = e.message();
                    ps.setLong(1, m.id());
                    ps.setLong(2, m.targetId());
                    ps.setObject(3, m.subscriptionId());
                    ps.setString(4, m.eventType());
                    ps.setString(5, m.mn());
                    ps.setObject(6, m.siteId());
                    ps.setObject(7, ts(m.occurredAt()));
                    ps.setString(8, m.payload());
                    ps.setInt(9, m.attempts());
                    ps.setString(10, e.dead() ? DEAD : PENDING);
                    ps.setObject(11, ts(e.nextAttemptAt() == null ? clock.instant() : e.nextAttemptAt()));
                    ps.setString(12, trim(e.error()));
                    ps.setObject(13, now);
                    ps.setObject(14, now);
                });
    }

    @Override
    public List<PushMessage> claimDue(long targetId, Instant now, int limit, Duration lease) {
        LocalDateTime nowTs = ts(now);
        List<PushMessage> candidates = jdbc.query("SELECT " + COLUMNS + " FROM eh_push_outbox "
                        + "WHERE target_id = ? AND status = 'PENDING' AND next_attempt_at <= ? "
                        + "AND (lease_until IS NULL OR lease_until < ?) ORDER BY id LIMIT ?",
                MESSAGE, targetId, nowTs, nowTs, limit);
        if (candidates.isEmpty()) {
            return candidates;
        }
        // 条件更新抢租约：别的节点刚抢走的那几条 update 影响 0 行，跳过
        LocalDateTime leaseUntil = ts(now.plus(lease));
        int[] counts = batch("UPDATE eh_push_outbox SET lease_until = ?, updated_at = ?, version = version + 1 "
                        + "WHERE id = ? AND status = 'PENDING' AND (lease_until IS NULL OR lease_until < ?)",
                candidates, (ps, m) -> {
                    ps.setObject(1, leaseUntil);
                    ps.setObject(2, nowTs);
                    ps.setLong(3, m.id());
                    ps.setObject(4, nowTs);
                });
        List<PushMessage> claimed = new ArrayList<>(candidates.size());
        int i = 0;
        for (int c : counts) {
            // 部分驱动批量更新返回 SUCCESS_NO_INFO（-2），视为成功
            if (c != 0) {
                claimed.add(candidates.get(i));
            }
            i++;
        }
        return claimed;
    }

    @Override
    public void delete(Collection<Long> ids) {
        if (ids.isEmpty()) {
            return;
        }
        batch("DELETE FROM eh_push_outbox WHERE id = ?", List.copyOf(ids), (ps, id) -> ps.setLong(1, id));
    }

    @Override
    public void reschedule(long id, int attempts, Instant nextAttemptAt, String error) {
        jdbc.update("UPDATE eh_push_outbox SET attempts = ?, next_attempt_at = ?, lease_until = NULL, last_error = ?, "
                + "updated_at = ?, version = version + 1 WHERE id = ?", attempts, ts(nextAttemptAt), trim(error),
                ts(clock.instant()), id);
    }

    @Override
    public void release(Collection<Long> ids) {
        if (ids.isEmpty()) {
            return;
        }
        batch("UPDATE eh_push_outbox SET lease_until = NULL WHERE id = ?", List.copyOf(ids),
                (ps, id) -> ps.setLong(1, id));
    }

    @Override
    public void markDead(long id, int attempts, String error) {
        jdbc.update("UPDATE eh_push_outbox SET status = 'DEAD', attempts = ?, lease_until = NULL, last_error = ?, "
                + "updated_at = ?, version = version + 1 WHERE id = ?", attempts, trim(error), ts(clock.instant()), id);
    }

    @Override
    public long countPending(long targetId) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM eh_push_outbox WHERE target_id = ? AND status = 'PENDING'",
                Long.class, targetId);
        return n == null ? 0 : n;
    }

    @Override
    public long countDead(Long targetId) {
        Long n = targetId == null
                ? jdbc.queryForObject("SELECT COUNT(*) FROM eh_push_outbox WHERE status = 'DEAD'", Long.class)
                : jdbc.queryForObject("SELECT COUNT(*) FROM eh_push_outbox WHERE status = 'DEAD' AND target_id = ?",
                Long.class, targetId);
        return n == null ? 0 : n;
    }

    @Override
    public PageResult<DeadLetter> deadLetters(Long targetId, Instant from, Instant to, int page, int size,
                                              Collection<Long> orgIds) {
        if (orgIds != null && orgIds.isEmpty()) {
            return PageResult.empty(page, size);
        }
        Where w = orgFilter(deadWhere(targetId, from, to), orgIds);
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM eh_push_outbox WHERE " + w.sql, Long.class,
                w.args.toArray());
        if (total == null || total == 0) {
            return PageResult.empty(page, size);
        }
        List<Object> args = new ArrayList<>(w.args);
        args.add(size);
        args.add((long) (page - 1) * size);
        List<DeadLetter> items = jdbc.query("SELECT " + COLUMNS + ", last_error, created_at, updated_at "
                + "FROM eh_push_outbox WHERE " + w.sql + " ORDER BY id DESC LIMIT ? OFFSET ?", DEAD_LETTER,
                args.toArray());
        return new PageResult<>(items, total, page, size);
    }

    @Override
    public PageResult<Record> page(Long targetId, String status, Instant from, Instant to, int page, int size,
                                   Collection<Long> orgIds) {
        if (orgIds != null && orgIds.isEmpty()) {
            return PageResult.empty(page, size);
        }
        StringBuilder sql = new StringBuilder("1 = 1");
        List<Object> args = new ArrayList<>();
        if (orgIds != null) {
            sql.append(" AND ").append(orgCondition(orgIds.size()));
            args.addAll(orgIds);
        }
        if (targetId != null) {
            sql.append(" AND target_id = ?");
            args.add(targetId);
        }
        if (status != null && !status.isBlank()) {
            sql.append(" AND status = ?");
            args.add(status.trim().toUpperCase(Locale.ROOT));
        }
        if (from != null) {
            sql.append(" AND created_at >= ?");
            args.add(ts(from));
        }
        if (to != null) {
            sql.append(" AND created_at < ?");
            args.add(ts(to));
        }
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM eh_push_outbox WHERE " + sql, Long.class,
                args.toArray());
        if (total == null || total == 0) {
            return PageResult.empty(page, size);
        }
        args.add(size);
        args.add((long) (page - 1) * size);
        List<Record> items = jdbc.query("SELECT " + COLUMNS + ", status, next_attempt_at, last_error, created_at, "
                + "updated_at FROM eh_push_outbox WHERE " + sql + " ORDER BY id DESC LIMIT ? OFFSET ?", (rs, n) -> {
            PushMessage m = message(rs, n);
            return new Record(m.id(), m.targetId(), m.subscriptionId(), m.eventType(), m.mn(), m.siteId(),
                    m.occurredAt(), rs.getString("status"), m.attempts(),
                    instant(rs.getObject("next_attempt_at", LocalDateTime.class)), rs.getString("last_error"),
                    m.payload(), instant(rs.getObject("created_at", LocalDateTime.class)),
                    instant(rs.getObject("updated_at", LocalDateTime.class)));
        }, args.toArray());
        return new PageResult<>(items, total, page, size);
    }

    @Override
    public boolean redeliver(long id, Instant now) {
        return jdbc.update("UPDATE eh_push_outbox SET status = 'PENDING', attempts = 0, next_attempt_at = ?, "
                + "lease_until = NULL, updated_at = ?, version = version + 1 WHERE id = ? AND status = 'DEAD'",
                ts(now), ts(now), id) > 0;
    }

    @Override
    public int redeliver(Long targetId, Instant from, Instant to, Instant now) {
        Where w = deadWhere(targetId, from, to);
        List<Object> args = new ArrayList<>(List.of(ts(now), ts(now)));
        args.addAll(w.args);
        return jdbc.update("UPDATE eh_push_outbox SET status = 'PENDING', attempts = 0, next_attempt_at = ?, "
                + "lease_until = NULL, updated_at = ?, version = version + 1 WHERE " + w.sql, args.toArray());
    }

    @Override
    public Long retryNow(long id, Instant now) {
        List<Long> target = jdbc.queryForList("SELECT target_id FROM eh_push_outbox WHERE id = ?", Long.class, id);
        if (target.isEmpty()) {
            return null;
        }
        // 死信：次数清零重新排队；待重发：提前到现在（正被别的节点占着的不动，它发完自然就结束了）
        jdbc.update("UPDATE eh_push_outbox SET attempts = CASE WHEN status = 'DEAD' THEN 0 ELSE attempts END, "
                + "status = 'PENDING', next_attempt_at = ?, updated_at = ?, version = version + 1 "
                + "WHERE id = ? AND (lease_until IS NULL OR lease_until < ?)", ts(now), ts(now), id, ts(now));
        return target.getFirst();
    }

    @Override
    public int deleteByTarget(long targetId) {
        return jdbc.update("DELETE FROM eh_push_outbox WHERE target_id = ?", targetId);
    }

    /** 死信查询条件：按进死信的时间（updated_at）筛选，「重新投递这段时间的死信」符合直觉。 */
    private static Where deadWhere(Long targetId, Instant from, Instant to) {
        StringBuilder sql = new StringBuilder("status = 'DEAD'");
        List<Object> args = new ArrayList<>();
        if (targetId != null) {
            sql.append(" AND target_id = ?");
            args.add(targetId);
        }
        if (from != null) {
            sql.append(" AND updated_at >= ?");
            args.add(ts(from));
        }
        if (to != null) {
            sql.append(" AND updated_at < ?");
            args.add(ts(to));
        }
        return new Where(sql.toString(), args);
    }

    /** 只要这些组织的站点的消息：站点 ID 为空（没登记的数采仪）的不要。 */
    private static Where orgFilter(Where w, Collection<Long> orgIds) {
        if (orgIds == null) {
            return w;
        }
        List<Object> args = new ArrayList<>(w.args);
        args.addAll(orgIds);
        return new Where(w.sql + " AND " + orgCondition(orgIds.size()), args);
    }

    private static String orgCondition(int n) {
        return "site_id IN (SELECT s.id FROM eh_site s WHERE s.org_id IN (" + String.join(", ",
                java.util.Collections.nCopies(n, "?")) + "))";
    }

    private record Where(String sql, List<Object> args) {
    }

    @FunctionalInterface
    private interface RowSetter<T> {
        void setValues(PreparedStatement ps, T item) throws SQLException;
    }

    /** 一次 JDBC 批量执行（调用方的列表都在几百条以内）。 */
    private <T> int[] batch(String sql, List<T> items, RowSetter<T> setter) {
        return jdbc.batchUpdate(sql, new BatchPreparedStatementSetter() {
            @Override
            public void setValues(PreparedStatement ps, int i) throws SQLException {
                setter.setValues(ps, items.get(i));
            }

            @Override
            public int getBatchSize() {
                return items.size();
            }
        });
    }

    private static final RowMapper<PushMessage> MESSAGE = JdbcOutboxStore::message;

    private static final RowMapper<DeadLetter> DEAD_LETTER = (rs, n) -> {
        PushMessage m = message(rs, n);
        return new DeadLetter(m.id(), m.targetId(), m.subscriptionId(), m.eventType(), m.mn(), m.siteId(),
                m.occurredAt(), m.attempts(), rs.getString("last_error"), m.payload(),
                instant(rs.getObject("created_at", LocalDateTime.class)),
                instant(rs.getObject("updated_at", LocalDateTime.class)));
    };

    private static PushMessage message(ResultSet rs, int n) throws SQLException {
        return new PushMessage(rs.getLong("id"), rs.getLong("target_id"), rs.getObject("subscription_id", Long.class),
                rs.getString("event_type"), rs.getString("mn"), rs.getObject("site_id", Long.class),
                instant(rs.getObject("occurred_at", LocalDateTime.class)), rs.getString("payload"),
                rs.getInt("attempts"));
    }

    /** 数据库一律存 UTC 墙钟时间，不受 JVM 时区影响（和 JPA 的 hibernate.jdbc.time_zone=UTC 一致）。 */
    private static LocalDateTime ts(Instant t) {
        return t == null ? null : LocalDateTime.ofInstant(t, ZoneOffset.UTC);
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }

    private static String trim(String s) {
        return s == null || s.length() <= ERROR_LENGTH ? s : s.substring(0, ERROR_LENGTH);
    }
}
