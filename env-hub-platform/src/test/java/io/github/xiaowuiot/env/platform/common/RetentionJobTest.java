package io.github.xiaowuiot.env.platform.common;

import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.platform.IntegrationTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 保留期清理：会一直增长的流水表超过保留期的删掉，还在用的（在线中、排队中、没关闭的、还在连的）不删；
 * 没带 AI、互联模块时它们的表不存在，跳过不报错。
 */
class RetentionJobTest extends IntegrationTestSupport {

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    RetentionJob retention;
    @Autowired
    io.github.xiaowuiot.env.platform.PlatformProperties props;

    private LocalDateTime ago(int days) {
        return DbTimes.toDb(clock.instant().minus(Duration.ofDays(days)));
    }

    private boolean exists(String table, long id) {
        return jdbc.queryForObject("select count(*) from " + table + " where id = ?", Integer.class, id) > 0;
    }

    @Test
    void oldRowsArePurgedAndLiveOnesKept() {
        long dau = Ids.next();
        // 上下线：已下线 200 天的删，200 天前上线至今在线的、刚下线的留着
        long oldOffline = Ids.next();
        long stillOnline = Ids.next();
        long recent = Ids.next();
        jdbc.update("insert into eh_online_log (id, dau_id, online_at, offline_at) values (?, ?, ?, ?)", oldOffline,
                dau, ago(201), ago(200));
        jdbc.update("insert into eh_online_log (id, dau_id, online_at, offline_at) values (?, ?, ?, null)",
                stillOnline, dau, ago(200));
        jdbc.update("insert into eh_online_log (id, dau_id, online_at, offline_at) values (?, ?, ?, ?)", recent, dau,
                ago(2), ago(1));
        // 命令记录和事件
        long oldCommand = Ids.next();
        long newCommand = Ids.next();
        long oldEvent = Ids.next();
        long newEvent = Ids.next();
        for (Object[] c : new Object[][]{{oldCommand, ago(200)}, {newCommand, ago(1)}}) {
            jdbc.update("insert into eh_command_record (id, dau_id, mn, cn, status, attempts, data_count, source, "
                    + "sent_at) values (?, ?, 'X', '2061', 'SUCCESS', 1, 0, 'AUTO', ?)", c[0], dau, c[1]);
        }
        jdbc.update("insert into eh_command_event (id, command_id, at, kind) values (?, ?, ?, 'SENT')", oldEvent,
                oldCommand, ago(200));
        jdbc.update("insert into eh_command_event (id, command_id, at, kind) values (?, ?, ?, 'SENT')", newEvent,
                newCommand, ago(1));
        // 修改留痕
        long oldRevision = Ids.next();
        jdbc.update("insert into eh_stat_revision (id, period, dau_id, factor_code, data_time, source, received_at, "
                + "revised_at, new_source) values (?, 'HOUR', ?, 'w01018', ?, 'UPLOAD', ?, ?, 'FETCH')", oldRevision,
                dau, ago(500), ago(500), ago(450));
        // 补采任务：结束很久的删，排队中的不删
        long oldDone = Ids.next();
        long oldQueued = Ids.next();
        for (Object[] t : new Object[][]{{oldDone, "SUCCESS"}, {oldQueued, "QUEUED"}}) {
            jdbc.update("insert into eh_backfill_task (id, dau_id, period, begin_time, end_time, status, attempts, "
                    + "data_count, source, created_at) values (?, ?, 'HOUR', ?, ?, ?, 0, 0, 'AUTO', ?)", t[0], dau,
                    ago(300), ago(300), t[1], ago(200));
        }
        // 未登记设备：40 天没出现的删，还在连的留着
        long gone = Ids.next();
        long active = Ids.next();
        String s = suffix();
        for (Object[] p : new Object[][]{{gone, "RG" + s, ago(40)}, {active, "RA" + s, ago(0)}}) {
            jdbc.update("insert into eh_pending_device (id, kind, mn, first_seen, last_seen, frame_count, status, "
                    + "created_at, updated_at, version) values (?, 'UNKNOWN', ?, ?, ?, 1, 'NEW', ?, ?, 0)", p[0], p[1],
                    ago(60), p[2], ago(60), p[2]);
        }
        // 报警：关闭一年多的删，没关闭的不管多老都留着
        long closed = Ids.next();
        long open = Ids.next();
        for (Object[] a : new Object[][]{{closed, "CLOSED", ago(400)}, {open, "OPEN", null}}) {
            jdbc.update("insert into eh_alarm (id, alarm_type, alarm_level, alarm_key, first_at, last_at, hits, "
                    + "status, close_at, created_at, updated_at) values (?, 'OFFLINE', 2, ?, ?, ?, 1, ?, ?, ?, ?)",
                    a[0], "k" + a[0], ago(500), ago(500), a[1], a[2], ago(500), ago(500));
        }

        Map<String, Integer> purged = retention.purgeAll();

        assertThat(exists("eh_online_log", oldOffline)).isFalse();
        assertThat(exists("eh_online_log", stillOnline)).isTrue();
        assertThat(exists("eh_online_log", recent)).isTrue();
        assertThat(exists("eh_command_record", oldCommand)).isFalse();
        assertThat(exists("eh_command_event", oldEvent)).isFalse();
        assertThat(exists("eh_command_record", newCommand)).isTrue();
        assertThat(exists("eh_command_event", newEvent)).isTrue();
        assertThat(exists("eh_stat_revision", oldRevision)).isFalse();
        assertThat(exists("eh_backfill_task", oldDone)).isFalse();
        assertThat(exists("eh_backfill_task", oldQueued)).isTrue();
        assertThat(exists("eh_pending_device", gone)).isFalse();
        assertThat(exists("eh_pending_device", active)).isTrue();
        assertThat(exists("eh_alarm", closed)).isFalse();
        assertThat(exists("eh_alarm", open)).isTrue();
        // 平台单独测试时没有 AI、互联的表：跳过
        assertThat(purged).containsKeys("eh_online_log", "eh_command_record", "eh_alarm")
                .doesNotContainKeys("eh_ai_call_log", "eh_push_outbox");
        // 默认不清理的（完整性、排放量）不碰
        assertThat(purged).doesNotContainKeys("eh_validity_hour", "eh_emission_hour");
        jdbc.update("delete from eh_backfill_task where id = ?", oldQueued);
        jdbc.update("delete from eh_alarm where id = ?", open);
    }

    /** 审计、登录日志、通知记录、过期的登录会话只由这个任务清（没有别的清理入口）。 */
    @Test
    void logsAndExpiredSessionsArePurged() {
        long audit = Ids.next();
        long login = Ids.next();
        long notify = Ids.next();
        long expired = Ids.next();
        long live = Ids.next();
        jdbc.update("insert into eh_audit_log (id, module, action, success, created_at, updated_at) "
                + "values (?, 'test', 'test', true, ?, ?)", audit, ago(400), ago(400));
        jdbc.update("insert into eh_login_log (id, success, created_at, updated_at) values (?, true, ?, ?)", login,
                ago(400), ago(400));
        jdbc.update("insert into eh_notify_record (id, channel_id, channel_type, status, attempts, sent_at, created_at, "
                + "updated_at) values (?, 1, 'WEBHOOK', 'SUCCESS', 1, ?, ?, ?)", notify, ago(400), ago(400), ago(400));
        jdbc.update("insert into eh_auth_session (id, user_id, refresh_hash, expires_at, created_at, updated_at) "
                + "values (?, 1, ?, ?, ?, ?)", expired, "old" + expired, ago(3), ago(10), ago(10));
        jdbc.update("insert into eh_auth_session (id, user_id, refresh_hash, expires_at, created_at, updated_at) "
                + "values (?, 1, ?, ?, ?, ?)", live, "new" + live, ago(-3), ago(1), ago(1));

        retention.purgeAll();

        assertThat(exists("eh_audit_log", audit)).isFalse();
        assertThat(exists("eh_login_log", login)).isFalse();
        assertThat(exists("eh_notify_record", notify)).isFalse();
        assertThat(exists("eh_auth_session", expired)).isFalse();
        assertThat(exists("eh_auth_session", live)).isTrue();
        jdbc.update("delete from eh_auth_session where id = ?", live);
    }

    @Test
    void batchesUntilDone() {
        long dau = Ids.next();
        Instant t = clock.instant().minus(Duration.ofDays(400));
        java.util.List<Object[]> rows = new java.util.ArrayList<>();
        for (int i = 0; i < 250; i++) {
            rows.add(new Object[]{Ids.next(), dau, DbTimes.toDb(t), DbTimes.toDb(t.plusSeconds(i))});
        }
        jdbc.batchUpdate("insert into eh_online_log (id, dau_id, online_at, offline_at) values (?, ?, ?, ?)", rows);
        int saved = props.getRetention().getBatchSize();
        props.getRetention().setBatchSize(100);
        Map<String, Integer> r;
        try {
            r = retention.purgeAll();
        } finally {
            props.getRetention().setBatchSize(saved);
        }
        assertThat(r.get("eh_online_log")).isGreaterThanOrEqualTo(250);
        assertThat(jdbc.queryForObject("select count(*) from eh_online_log where dau_id = ?", Integer.class, dau))
                .isZero();
    }
}
