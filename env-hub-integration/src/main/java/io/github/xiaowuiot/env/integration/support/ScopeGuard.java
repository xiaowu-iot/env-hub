package io.github.xiaowuiot.env.integration.support;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.ops.LinkStatus;
import io.github.xiaowuiot.env.core.security.AccessGuard;
import io.github.xiaowuiot.env.integration.IntegrationError;
import io.github.xiaowuiot.env.platform.common.DataScope;
import io.github.xiaowuiot.env.platform.org.OrgHierarchy;
import io.github.xiaowuiot.env.platform.security.DataScopeResolver;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 互联配置的数据权限：
 * <ul>
 *   <li>推送目标、订阅、转发上级平台和绑定是全平台共用的配置，只有不受数据范围限制的用户（超级管理员、后台任务）能改，
 *       受限用户（包括拿到「管理员」角色的子组织管理员）改一律 403，见 {@link #requireUnrestricted()}</li>
 *   <li>配置站点范围时，普通管理员只能选自己看得到的站点，见 {@link #check(SiteScope)}</li>
 *   <li>受限用户读的时候按数据范围过滤，见 {@link #scope()}、{@link #related(SiteScope)}</li>
 * </ul>
 * 没有平台模块（只开互联角色）时没有登录用户，不检查。
 */
@Component
@ConditionalOnHubRole(HubRole.INTEGRATION)
@RequiredArgsConstructor
public class ScopeGuard {

    private final ObjectProvider<AccessGuard> guards;
    private final ObjectProvider<DataScopeResolver> scopes;
    private final ObjectProvider<OrgHierarchy> hierarchy;

    /** 当前用户的数据范围；没有平台模块时不受限。 */
    public DataScope scope() {
        DataScopeResolver r = scopes.getIfAvailable();
        return r == null ? DataScope.ALL : r.current();
    }

    public boolean unrestricted() {
        return scope().unrestricted();
    }

    /** 改全局配置前调用：受限用户 403。 */
    public void requireUnrestricted() {
        if (!unrestricted()) {
            throw new BizException(CommonError.FORBIDDEN, Messages.get("integration.globalOnly"));
        }
    }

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

    /**
     * 这个站点范围和当前用户的数据范围有没有交集（受限用户只看和本组织站点相关的订阅）：
     * 全部站点算相关；按组织时，选的组织在用户范围内或者是用户所在组织的上级；按站点时，有一个站点在用户范围内。
     */
    public boolean related(SiteScope scope) {
        DataScope mine = scope();
        if (mine.unrestricted()) {
            return true;
        }
        if (mine.orgIds().isEmpty()) {
            return false;
        }
        return switch (scope.type()) {
            case ALL -> true;
            case ORG -> scope.ids().stream().anyMatch(o -> mine.allows(o) || containsMine(o, mine));
            case SITE -> {
                AccessGuard guard = guards.getIfAvailable();
                yield guard == null || scope.ids().stream().anyMatch(site -> canSee(guard, site));
            }
        };
    }

    /**
     * 链路状态给受限用户看时去掉名称和说明（名称是全局配置，说明里有对端地址和错误）；不受限的、后台任务原样返回。
     */
    public static List<LinkStatus> forCaller(List<LinkStatus> links, ObjectProvider<ScopeGuard> guard) {
        ScopeGuard g = guard.getIfAvailable();
        if (g == null || g.unrestricted()) {
            return links;
        }
        return links.stream().map(l -> new LinkStatus(l.category(), l.id(), null, l.state(), null, l.since())).toList();
    }

    private boolean containsMine(long org, DataScope mine) {
        OrgHierarchy h = hierarchy.getIfAvailable();
        return h != null && mine.orgIds().stream().anyMatch(o -> h.contains(org, o));
    }

    private static boolean canSee(AccessGuard guard, long siteId) {
        try {
            guard.checkSite(siteId);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }
}
