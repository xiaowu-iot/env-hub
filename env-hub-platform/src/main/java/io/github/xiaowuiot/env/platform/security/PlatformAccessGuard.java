package io.github.xiaowuiot.env.platform.security;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.device.DeviceDirectory;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.security.AccessGuard;
import io.github.xiaowuiot.env.platform.common.DataScope;
import io.github.xiaowuiot.env.platform.web.ClientInfo;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.function.Predicate;

/**
 * 数据权限（core {@link AccessGuard} 的实现），给互联、AI 模块用：非超级管理员只能访问自己组织及下级组织的站点和数采仪。
 * 后台调用（不在 Web 请求里、也没有登录用户）不受限，约定同 {@link DataScopeResolver}。
 */
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
public class PlatformAccessGuard implements AccessGuard {

    private final DataScopeResolver scopes;
    private final DeviceDirectory directory;
    private final SiteOrgLookup sites;

    public PlatformAccessGuard(DataScopeResolver scopes, DeviceDirectory directory, SiteOrgLookup sites) {
        this.scopes = scopes;
        this.directory = directory;
        this.sites = sites;
    }

    @Override
    public Optional<CurrentUser> currentUser() {
        return SecurityContexts.principal().map(AuthPrincipal::toCurrentUser);
    }

    @Override
    public void checkDevice(String mn) {
        DataScope scope = scopes.current();
        if (!scope.unrestricted() && !scope.allows(directory.resolve(mn).orgId())) {
            throw new BizException(CommonError.FORBIDDEN, Messages.get("platform.scope.noDevice"));
        }
    }

    @Override
    public void checkSite(long siteId) {
        DataScope scope = scopes.current();
        if (scope.unrestricted()) {
            return;
        }
        Long orgId = sites.orgOf(siteId).orElseThrow(() -> BizException.notFound(Messages.get("platform.entity.site")));
        if (!scope.allows(orgId)) {
            throw new BizException(CommonError.FORBIDDEN, Messages.get("platform.scope.noSite"));
        }
    }

    @Override
    public boolean hasPermission(String permission) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof AuthPrincipal)) {
            return ClientInfo.currentRequest().isEmpty();
        }
        return auth.getAuthorities().stream().map(GrantedAuthority::getAuthority).anyMatch(permission::equals);
    }

    @Override
    public boolean unrestricted() {
        return scopes.current().unrestricted();
    }

    @Override
    public Predicate<Long> orgFilter() {
        DataScope scope = scopes.current();
        return scope::allows;
    }
}
