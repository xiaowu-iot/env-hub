package io.github.xiaowuiot.env.platform.security;

import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.common.DataScope;
import io.github.xiaowuiot.env.platform.org.OrgHierarchy;
import io.github.xiaowuiot.env.platform.web.ClientInfo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Set;

/**
 * 算当前用户的数据范围：本组织及全部下级。
 * <p>
 * 约定：没有登录用户时，如果是在 Web 请求里（理论上被过滤链拦住了，兜底）返回空范围；
 * 不在 Web 请求里（定时任务、事件订阅、Agent 后台运行）视为系统调用，不受限。
 */
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class DataScopeResolver {

    private static final DataScope NOTHING = DataScope.of(Set.of());

    private final OrgHierarchy hierarchy;

    public DataScope current() {
        return SecurityContexts.principal().map(this::of)
                .orElseGet(() -> ClientInfo.currentRequest().isPresent() ? NOTHING : DataScope.ALL);
    }

    public DataScope of(AuthPrincipal principal) {
        return principal.superAdmin() ? DataScope.ALL : DataScope.of(hierarchy.subtree(principal.orgId()));
    }

    /** 组织不在当前用户范围内时抛 403。 */
    public void checkOrg(Long orgId) {
        if (!current().allows(orgId)) {
            throw new BizException(CommonError.FORBIDDEN, Messages.get("platform.scope.noOrg"));
        }
    }
}
