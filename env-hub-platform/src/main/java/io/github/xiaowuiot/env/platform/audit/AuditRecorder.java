package io.github.xiaowuiot.env.platform.audit;

import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.common.AsyncBatchWriter;
import io.github.xiaowuiot.env.platform.web.ClientInfo;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;

/**
 * 审计日志、登录日志的异步写入。写库慢或失败不影响接口。
 */
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
public class AuditRecorder {

    private final AsyncBatchWriter<AuditLog> auditWriter;
    private final AsyncBatchWriter<LoginLog> loginWriter;

    public AuditRecorder(AuditLogRepository audits, LoginLogRepository logins, TransactionTemplate tx) {
        this.auditWriter = new AsyncBatchWriter<>("audit-log", 10_000, 200, Duration.ofMillis(500),
                batch -> tx.executeWithoutResult(s -> audits.saveAll(batch)));
        this.loginWriter = new AsyncBatchWriter<>("login-log", 10_000, 200, Duration.ofMillis(500),
                batch -> tx.executeWithoutResult(s -> logins.saveAll(batch)));
    }

    /**
     * @param userId 操作人，后台任务为空
     */
    public void audit(Long userId, String username, String module, String action, String target, boolean success,
                      String error, long durationMs, ClientInfo client) {
        AuditLog log = new AuditLog();
        log.setUserId(userId);
        log.setUsername(username);
        log.setModule(module);
        log.setAction(action);
        log.setTarget(truncate(target, 255));
        log.setSuccess(success);
        log.setError(truncate(error, 500));
        log.setDurationMs(durationMs);
        log.setIp(client.ip());
        log.setUserAgent(client.userAgent());
        auditWriter.offer(log);
    }

    public void login(Long userId, String username, boolean success, String reason, ClientInfo client) {
        LoginLog log = new LoginLog();
        log.setUserId(userId);
        log.setUsername(truncate(username, 64));
        log.setSuccess(success);
        log.setReason(truncate(reason, 128));
        log.setIp(client.ip());
        log.setUserAgent(client.userAgent());
        loginWriter.offer(log);
    }

    @PreDestroy
    void close() {
        auditWriter.close();
        loginWriter.close();
    }

    static String truncate(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
