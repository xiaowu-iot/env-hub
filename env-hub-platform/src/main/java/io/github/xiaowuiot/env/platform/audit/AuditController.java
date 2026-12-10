package io.github.xiaowuiot.env.platform.audit;

import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.common.ApiResponse;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.common.DataScope;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import io.github.xiaowuiot.env.platform.common.Specs;
import io.github.xiaowuiot.env.platform.security.DataScopeResolver;
import io.github.xiaowuiot.env.platform.user.User;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

/**
 * 操作审计和登录日志查询。非超级管理员只能看到自己数据范围内用户的记录。
 */
@Tag(name = "审计日志")
@RestController
@RequestMapping("/api/v1")
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class AuditController {

    private final AuditLogRepository audits;
    private final LoginLogRepository logins;
    private final DataScopeResolver scopes;

    public record AuditQuery(String username, String module, Boolean success, Instant from, Instant to) {
    }

    public record AuditView(long id, Long userId, String username, String module, String action, String target,
                            boolean success, String error, long durationMs, String ip, String userAgent,
                            Instant createdAt) {
    }

    public record LoginView(long id, Long userId, String username, boolean success, String reason, String ip,
                            String userAgent, Instant createdAt) {
    }

    @Operation(summary = "操作审计", description = "谁在什么时候对什么做了什么、结果、耗时")
    @PreAuthorize("hasAuthority('audit:view')")
    @GetMapping("/audit-logs")
    public ApiResponse<PageResult<AuditView>> auditLogs(AuditQuery q, PageQuery page) {
        Specification<AuditLog> spec = this.<AuditLog>userScope(scopes.current())
                .and(Specs.eq("username", q.username()))
                .and(Specs.eq("module", q.module()))
                .and(Specs.eq("success", q.success()))
                .and(Specs.between("createdAt", q.from(), q.to()));
        return ApiResponse.ok(PageQuery.result(audits.findAll(spec, page.pageable()), a -> new AuditView(a.getId(),
                a.getUserId(), a.getUsername(), a.getModule(), actionName(a.getAction()), a.getTarget(), a.isSuccess(),
                a.getError(), a.getDurationMs(), a.getIp(), a.getUserAgent(), a.getCreatedAt())));
    }

    /** 审计里存的是写入时的中文操作名，显示时按当前语言翻译，没有翻译的原样返回。 */
    private static String actionName(String action) {
        return action == null ? null : Messages.getOrDefault("platform.audit.action." + action.replace(' ', '_'), action);
    }

    @Operation(summary = "登录日志", description = "成功和失败的登录，含 IP 和客户端")
    @PreAuthorize("hasAuthority('audit:view')")
    @GetMapping("/login-logs")
    public ApiResponse<PageResult<LoginView>> loginLogs(AuditQuery q, PageQuery page) {
        Specification<LoginLog> spec = this.<LoginLog>userScope(scopes.current())
                .and(Specs.eq("username", q.username()))
                .and(Specs.eq("success", q.success()))
                .and(Specs.between("createdAt", q.from(), q.to()));
        return ApiResponse.ok(PageQuery.result(logins.findAll(spec, page.pageable()), l -> new LoginView(l.getId(),
                l.getUserId(), l.getUsername(), l.isSuccess(), l.getReason(), l.getIp(), l.getUserAgent(),
                l.getCreatedAt())));
    }

    /** 日志没有组织列：按操作人所在组织过滤（子查询）。 */
    private <T> Specification<T> userScope(DataScope scope) {
        if (scope.unrestricted()) {
            return Specification.unrestricted();
        }
        return (root, query, cb) -> {
            var sub = query.subquery(Long.class);
            var user = sub.from(User.class);
            sub.select(user.get("id")).where(user.get("orgId").in(scope.orgIds()));
            return root.get("userId").in(sub);
        };
    }
}
