package io.github.xiaowuiot.env.integration.support;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.security.AccessGuard;
import io.github.xiaowuiot.env.integration.IntegrationError;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * 配置站点范围时的数据权限检查：普通管理员只能把自己看得到的站点往外推，不能借推送把别的组织的数据转走。
 * 没有平台模块（只开互联角色）时没有登录用户，不检查。
 */
@Component
@ConditionalOnHubRole(HubRole.INTEGRATION)
@RequiredArgsConstructor
public class ScopeGuard {

    private final ObjectProvider<AccessGuard> guards;

    public void check(SiteScope scope) {
        AccessGuard guard = guards.getIfAvailable();
        if (guard == null) {
            return;
        }
        var user = guard.currentUser();
        if (user.isEmpty() || user.get().superAdmin()) {
            return;
        }
        switch (scope.type()) {
            case ALL -> throw BizException.i18n(IntegrationError.SCOPE_FORBIDDEN, "push.scope.adminOnly");
            case ORG -> {
                var visible = guard.orgFilter();
                for (Long org : scope.ids()) {
                    if (!visible.test(org)) {
                        throw new BizException(IntegrationError.SCOPE_FORBIDDEN);
                    }
                }
            }
            case SITE -> scope.ids().forEach(guard::checkSite);
        }
    }
}
