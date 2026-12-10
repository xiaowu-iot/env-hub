package io.github.xiaowuiot.env.platform.security;

import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;

import java.io.Serial;
import java.util.Collection;

/**
 * 校验通过的访问令牌。权限不放在令牌里，而是每次按用户从缓存取：角色改了、账号停用了能及时生效。
 */
public final class PlatformAuthentication extends AbstractAuthenticationToken {

    @Serial
    private static final long serialVersionUID = 1L;

    private final AuthPrincipal principal;
    private final transient String token;

    public PlatformAuthentication(AuthPrincipal principal, String token, Collection<? extends GrantedAuthority> authorities) {
        super(authorities);
        this.principal = principal;
        this.token = token;
        setAuthenticated(true);
    }

    @Override
    public AuthPrincipal getPrincipal() {
        return principal;
    }

    @Override
    public Object getCredentials() {
        return token;
    }

    @Override
    public String getName() {
        return principal.username();
    }
}
