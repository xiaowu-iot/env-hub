package io.github.xiaowuiot.env.access.store;

import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.Collections;
import java.util.List;

/**
 * 接入层流水表的删除（{@link io.github.xiaowuiot.env.core.retention.AccessRetention} 的实现，保留期清理用）：上下线记录、命令记录和命令事件、未登记 / 待激活设备。
 * 清理任务（保留天数、何时跑、租约）由平台的保留期任务负责，这里只提供按时间分批删除的方法。
 * <p>
 * 每批先按时间查出一批 ID 再按 ID 删，不用带 LIMIT 的 DELETE（H2、MySQL 写法不一样），一批一个短事务，
 * 不长时间锁表。都只删已经结束的：没下线的上线记录、还在进行中的命令不删。
 */
public final class AccessPurge implements io.github.xiaowuiot.env.core.retention.AccessRetention {

    /** 每批默认删多少行 */
    public static final int DEFAULT_BATCH = 1000;

    private final JdbcTemplate jdbc;
    private final int batch;

    public AccessPurge(JdbcTemplate jdbc) {
        this(jdbc, DEFAULT_BATCH);
    }

    public AccessPurge(JdbcTemplate jdbc, int batch) {
        this.jdbc = jdbc;
        this.batch = Math.max(1, batch);
    }

    /** 删掉 {@code before} 之前就已经下线的上下线记录（eh_online_log），返回删了几行。 */
    @Override
    public int purgeOnlineLogs(Instant before) {
        return loop("select id from eh_online_log where offline_at is not null and offline_at < ? order by id",
                before, ids -> jdbc.update("delete from eh_online_log where id in (" + marks(ids) + ")",
                        ids.toArray()));
    }

    /**
     * 删掉 {@code before} 之前下发、已经结束的命令记录（eh_command_record）和它们的时间线（eh_command_event），
     * 返回删了几条命令。
     */
    @Override
    public int purgeCommands(Instant before) {
        return loop("select id from eh_command_record where sent_at < ? "
                + "and status not in ('SENT', 'ACCEPTED', 'RECEIVING') order by id", before, ids -> {
            jdbc.update("delete from eh_command_event where command_id in (" + marks(ids) + ")", ids.toArray());
            return jdbc.update("delete from eh_command_record where id in (" + marks(ids) + ")", ids.toArray());
        });
    }

    /**
     * 删掉最后一次出现在 {@code before} 之前的未登记 / 待激活设备记录（eh_pending_device），返回删了几行。
     *
     * @param kind       UNKNOWN（未登记）或 ACTIVATION（待激活），null 表示两种都删
     * @param includeNew 是否连还没处理的（status = NEW）也删；false 只删已登记、已忽略的
     */
    @Override
    public int purgePendingDevices(String kind, Instant before, boolean includeNew) {
        String sql = "select id from eh_pending_device where last_seen < ?"
                + (kind == null ? "" : " and kind = '" + ("ACTIVATION".equals(kind) ? "ACTIVATION" : "UNKNOWN") + "'")
                + (includeNew ? "" : " and status <> 'NEW'") + " order by id";
        return loop(sql, before, ids -> jdbc.update("delete from eh_pending_device where id in (" + marks(ids) + ")",
                ids.toArray()));
    }

    private interface Delete {
        int apply(List<Long> ids);
    }

    private int loop(String select, Instant before, Delete delete) {
        int total = 0;
        while (true) {
            List<Long> ids = jdbc.queryForList(select + " limit " + batch, Long.class, Db.toDb(before));
            if (ids.isEmpty()) {
                return total;
            }
            total += delete.apply(ids);
            if (ids.size() < batch) {
                return total;
            }
        }
    }

    private static String marks(List<Long> ids) {
        return String.join(", ", Collections.nCopies(ids.size(), "?"));
    }
}
