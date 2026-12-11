package io.github.xiaowuiot.env.integration.push;

import io.github.xiaowuiot.env.core.common.Ids;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

/**
 * 推送分钟统计（{@code eh_push_stat_minute}）。集群下多个节点同一分钟各写各的增量，用「先加后插」合并。
 */
public class PushStatStore {

    /**
     * 一分钟的统计。
     *
     * @param avgLatencyMs 平均耗时，毫秒
     */
    public record Minute(Instant minute, long success, long failure, long dead, long spilled, double avgLatencyMs,
                         int maxBacklog) {
    }

    private final JdbcTemplate jdbc;

    public PushStatStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void add(long targetId, Instant minute, TargetStats.Delta d, Instant now) {
        LocalDateTime m = utc(minute);
        LocalDateTime n = utc(now);
        int updated = jdbc.update("UPDATE eh_push_stat_minute SET success = success + ?, failure = failure + ?, "
                        + "dead = dead + ?, spilled = spilled + ?, latency_ms_sum = latency_ms_sum + ?, "
                        + "latency_count = latency_count + ?, max_backlog = GREATEST(max_backlog, ?), updated_at = ?, "
                        + "version = version + 1 WHERE target_id = ? AND minute_at = ?",
                d.success(), d.failure(), d.dead(), d.spilled(), d.latencyMsSum(), d.latencyCount(), d.maxBacklog(), n,
                targetId, m);
        if (updated > 0) {
            return;
        }
        try {
            jdbc.update("INSERT INTO eh_push_stat_minute (id, target_id, minute_at, success, failure, dead, spilled, "
                            + "latency_ms_sum, latency_count, max_backlog, created_at, updated_at, version) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0)",
                    Ids.next(), targetId, m, d.success(), d.failure(), d.dead(), d.spilled(), d.latencyMsSum(),
                    d.latencyCount(), d.maxBacklog(), n, n);
        } catch (DuplicateKeyException e) {
            // 另一个节点刚插入了同一分钟，再加一次
            add(targetId, minute, d, now);
        }
    }

    public List<Minute> query(long targetId, Instant from, Instant to) {
        return jdbc.query("SELECT minute_at, success, failure, dead, spilled, latency_ms_sum, latency_count, max_backlog "
                        + "FROM eh_push_stat_minute WHERE target_id = ? AND minute_at >= ? AND minute_at < ? ORDER BY minute_at",
                (rs, i) -> {
                    long count = rs.getLong("latency_count");
                    return new Minute(rs.getObject("minute_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                            rs.getLong("success"), rs.getLong("failure"), rs.getLong("dead"), rs.getLong("spilled"),
                            count == 0 ? 0 : rs.getLong("latency_ms_sum") / (double) count, rs.getInt("max_backlog"));
                }, targetId, utc(from), utc(to));
    }

    /** 全部目标按分钟合计（积压取各目标里最大的）。 */
    public List<Minute> queryAll(Instant from, Instant to) {
        return jdbc.query("SELECT minute_at, SUM(success) success, SUM(failure) failure, SUM(dead) dead, "
                        + "SUM(spilled) spilled, SUM(latency_ms_sum) latency_ms_sum, SUM(latency_count) latency_count, "
                        + "MAX(max_backlog) max_backlog FROM eh_push_stat_minute WHERE minute_at >= ? AND minute_at < ? "
                        + "GROUP BY minute_at ORDER BY minute_at",
                (rs, i) -> {
                    long count = rs.getLong("latency_count");
                    return new Minute(rs.getObject("minute_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                            rs.getLong("success"), rs.getLong("failure"), rs.getLong("dead"), rs.getLong("spilled"),
                            count == 0 ? 0 : rs.getLong("latency_ms_sum") / (double) count, rs.getInt("max_backlog"));
                }, utc(from), utc(to));
    }

    public int purgeBefore(Instant before) {
        return jdbc.update("DELETE FROM eh_push_stat_minute WHERE minute_at < ?", utc(before));
    }

    public int deleteByTarget(long targetId) {
        return jdbc.update("DELETE FROM eh_push_stat_minute WHERE target_id = ?", targetId);
    }

    private static LocalDateTime utc(Instant t) {
        return LocalDateTime.ofInstant(t, ZoneOffset.UTC);
    }
}
