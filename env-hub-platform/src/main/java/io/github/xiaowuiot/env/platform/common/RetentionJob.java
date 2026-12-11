package io.github.xiaowuiot.env.platform.common;

import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.PlatformProperties;
import io.github.xiaowuiot.env.platform.audit.AuditLogRepository;
import io.github.xiaowuiot.env.platform.audit.LoginLogRepository;
import io.github.xiaowuiot.env.platform.lease.Leases;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.function.ToIntFunction;

/**
 * 每天凌晨按保留天数清理流水类数据（审计、登录日志）。监测数据按月分表，清理由数据存储自己负责。
 */
@Slf4j
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class RetentionJob {

    private final AuditLogRepository audits;
    private final LoginLogRepository logins;
    private final PlatformProperties props;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final Leases leases;

    /** 多个平台节点时只有持有租约的节点清理。 */
    @Scheduled(cron = "0 30 3 * * *")
    public void purge() {
        if (!leases.holds(Leases.RETENTION)) {
            return;
        }
        var r = props.getRetention();
        purge("审计日志", r.getAuditLogDays(), audits::deleteBefore);
        purge("登录日志", r.getLoginLogDays(), logins::deleteBefore);
    }

    private void purge(String what, int days, ToIntFunction<Instant> delete) {
        if (days <= 0) {
            return;
        }
        try {
            Instant before = clock.instant().minus(Duration.ofDays(days));
            Integer n = tx.execute(s -> delete.applyAsInt(before));
            if (n != null && n > 0) {
                log.info("清理 {} 天前的{} {} 条", days, what, n);
            }
        } catch (RuntimeException e) {
            log.warn("清理{}失败：{}", what, e.toString());
        }
    }
}
