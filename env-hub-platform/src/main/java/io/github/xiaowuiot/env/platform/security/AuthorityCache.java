package io.github.xiaowuiot.env.platform.security;

import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.LoadingCache;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.PlatformProperties;
import io.github.xiaowuiot.env.platform.user.Permission;
import io.github.xiaowuiot.env.platform.user.PermissionRepository;
import io.github.xiaowuiot.env.platform.user.RoleRepository;
import io.github.xiaowuiot.env.platform.user.User;
import io.github.xiaowuiot.env.platform.user.UserRepository;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * 用户权限缓存：每个请求都要按用户 ID 取权限，不能每次查库。
 * 本节点改了用户 / 角色立即失效；集群下其他节点在 {@code authority-cache-ttl} 内生效。
 */
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
public class AuthorityCache {

    private final UserRepository users;
    private final RoleRepository roles;
    private final PermissionRepository permissions;
    private final LoadingCache<Long, Optional<UserAuthority>> cache;

    public AuthorityCache(UserRepository users, RoleRepository roles, PermissionRepository permissions,
                          PlatformProperties props) {
        this.users = users;
        this.roles = roles;
        this.permissions = permissions;
        this.cache = Caffeine.newBuilder()
                .maximumSize(50_000)
                .expireAfterWrite(props.getSecurity().getAuthorityCacheTtl())
                .build(this::load);
    }

    public Optional<UserAuthority> get(long userId) {
        return cache.get(userId);
    }

    public void invalidate(long userId) {
        cache.invalidate(userId);
    }

    /** 角色变了影响一批用户，直接全部失效。 */
    public void invalidateAll() {
        cache.invalidateAll();
    }

    private Optional<UserAuthority> load(Long userId) {
        return users.findById(userId).map(this::toAuthority);
    }

    private UserAuthority toAuthority(User u) {
        Set<String> codes = u.isSuperAdmin()
                ? permissions.findAll().stream().map(Permission::getCode).collect(Collectors.toCollection(TreeSet::new))
                : roles.findAllById(u.getRoleIds()).stream().flatMap(r -> r.getPermissions().stream())
                .collect(Collectors.toCollection(TreeSet::new));
        return new UserAuthority(u.getId(), u.getUsername(), u.getDisplayName(), u.getOrgId(), u.isSuperAdmin(),
                u.isEnabled(), Set.copyOf(codes));
    }

    /**
     * 用户权限快照。
     */
    public record UserAuthority(long userId, String username, String displayName, long orgId, boolean superAdmin,
                                boolean enabled, Set<String> permissions) {

        public List<GrantedAuthority> authorities() {
            return permissions.stream().<GrantedAuthority>map(SimpleGrantedAuthority::new).toList();
        }

        public boolean has(String permission) {
            return superAdmin || permissions.contains(permission);
        }
    }
}
