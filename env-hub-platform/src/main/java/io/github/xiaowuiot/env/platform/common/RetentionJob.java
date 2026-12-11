package io.github.xiaowuiot.env.platform.common;

import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.PlatformProperties;
import io.github.xiaowuiot.env.platform.lease.Leases;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 保留期清理：每天凌晨把会一直增长的流水表里超过保留期的行分批删掉。全平台只有这一个清理任务（监测数据分表另由
 * {@link io.github.xiaowuiot.env.platform.data.DataRetentionJob} 整表删），多个平台节点时只有持有租约的节点跑。
 * <p>
 * 接入层、AI、互联模块的表也在这里清：平台不依赖那两个模块，按表名直接删，表不存在（没带那个模块）时跳过；
 * 保留天数沿用那些模块原来的配置项。保留天数为 0 表示不清理。
 */
@Slf4j
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class RetentionJob {

    private final PlatformProperties props;
    private final JdbcTemplate jdbc;
    private final Environment env;
    private final Clock clock;
    private final Leases leases;

    /** 多个平台节点时只有持有租约的节点清理。 */
    @Scheduled(cron = "0 30 3 * * *")
    public void purge() {
        if (!leases.holds(Leases.RETENTION)) {
            return;
        }
        purgeAll();
    }

    /** 清一遍，返回每张表删掉的行数（测试用）。 */
    public Map<String, Integer> purgeAll() {
        var r = props.getRetention();
        Map<String, Boolean> tables = new HashMap<>();
        Map<String, Integer> out = new LinkedHashMap<>();
        // 平台
        rows(out, tables, "eh_audit_log", "created_at < ?", r.getAuditLogDays());
        rows(out, tables, "eh_login_log", "created_at < ?", r.getLoginLogDays());
        rows(out, tables, "eh_notify_record", "sent_at < ?", props.getNotify().getRecordRetentionDays());
        rows(out, tables, "eh_auth_session", "expires_at < ?", 1);
        rows(out, tables, "eh_stat_revision", "revised_at < ?", r.getStatRevisionDays());
        rows(out, tables, "eh_backfill_task", "status not in ('QUEUED', 'RUNNING') and created_at < ?",
                r.getBackfillTaskDays());
        rows(out, tables, "eh_alarm", "status = 'CLOSED' and close_at < ?", r.getClosedAlarmDays());
        rows(out, tables, "eh_validity_hour", "hour_at < ?", r.getValidityHourDays());
        rows(out, tables, "eh_emission_hour", "hour_at < ?", r.getEmissionDays());
        rows(out, tables, "eh_emission_day", "day_at < ?", r.getEmissionDays());
        // 接入层写的
        rows(out, tables, "eh_online_log", "offline_at < ?", r.getOnlineLogDays());
        rows(out, tables, "eh_command_event",
                "command_id in (select id from eh_command_record where sent_at < ?)", r.getCommandDays());
        rows(out, tables, "eh_command_record", "sent_at < ?", r.getCommandDays());
        // 一直没再出现的未登记 / 待激活设备，和处理过的（还在连的会持续刷新 last_seen，不会被删）
        rows(out, tables, "eh_pending_device", "last_seen < ?", r.getPendingDeviceDays());
        // AI（eh.ai.*）
        int aiLog = env.getProperty("eh.ai.log-retention-days", Integer.class, 30);
        rows(out, tables, "eh_ai_call_log", "occurred_at < ?", aiLog);
        rows(out, tables, "eh_ai_tool_log", "occurred_at < ?", aiLog);
        rows(out, tables, "eh_ai_diagnosis", "created_at < ?",
                env.getProperty("eh.ai.assist.diagnosis-retention-days", Integer.class, 180));
        int patrol = env.getProperty("eh.ai.patrol.retention-days", Integer.class, 90);
        rows(out, tables, "eh_ai_patrol_finding",
                "report_id in (select id from eh_ai_patrol_report where started_at < ?)", patrol);
        rows(out, tables, "eh_ai_patrol_report", "started_at < ?", patrol);
        rows(out, tables, "eh_ai_message",
                "conversation_id in (select id from eh_ai_conversation where last_active_at < ?)",
                r.getAiConversationDays());
        rows(out, tables, "eh_ai_conversation", "last_active_at < ?", r.getAiConversationDays());
        rows(out, tables, "eh_ai_pending_action", "status not in ('PENDING', 'EXECUTING') and updated_at < ?",
                r.getAiActionDays());
        // 互联（eh.integration.*）；HJ 212 转发队列的已发、死信由转发模块维护队列时一起清
        rows(out, tables, "eh_push_outbox", "status = 'DEAD' and updated_at < ?", r.getPushDeadDays());
        rows(out, tables, "eh_push_stat_minute", "minute_at < ?",
                env.getProperty("eh.integration.push.stats-retention-days", Integer.class, 7));
        return out;
    }

    /** 分批删一张表里超过保留期的行（每批 batchSize 行，避免一次删太多长时间锁表）。 */
    private void rows(Map<String, Integer> out, Map<String, Boolean> tables, String table, String where, int days) {
        if (days <= 0 || !tables.computeIfAbsent(table, this::exists)) {
            return;
        }
        int batch = Math.max(100, props.getRetention().getBatchSize());
        Object cutoff = DbTimes.toDb(clock.instant().minus(Duration.ofDays(days)));
        int total = 0;
        try {
            int n;
            do {
                n = jdbc.update("delete from " + table + " where " + where + " limit " + batch, cutoff);
                total += n;
            } while (n == batch);
            if (total > 0) {
                log.info("{} 删除超过保留期（{} 天）的数据 {} 行", table, days, total);
            }
        } catch (RuntimeException e) {
            log.warn("清理 {} 过期数据失败：{}", table, e.toString());
        }
        out.merge(table, total, Integer::sum);
    }

    /** 表在不在（没带 AI、互联模块时它们的表不存在）。 */
    private boolean exists(String table) {
        try {
            Boolean found = jdbc.execute((Connection c) -> {
                DatabaseMetaData md = c.getMetaData();
                for (String name : new String[]{table, table.toUpperCase(Locale.ROOT)}) {
                    try (ResultSet rs = md.getTables(c.getCatalog(), null, name, new String[]{"TABLE"})) {
                        if (rs.next()) {
                            return true;
                        }
                    }
                }
                return false;
            });
            return Boolean.TRUE.equals(found);
        } catch (RuntimeException e) {
            log.warn("检查表 {} 是否存在失败：{}", table, e.toString());
            return false;
        }
    }
}
