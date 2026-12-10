package io.github.xiaowuiot.env.platform.user;

import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.common.DataScope;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import io.github.xiaowuiot.env.platform.common.PlatformError;
import io.github.xiaowuiot.env.platform.common.Specs;
import io.github.xiaowuiot.env.platform.security.AuthPrincipal;
import io.github.xiaowuiot.env.platform.security.AuthService;
import io.github.xiaowuiot.env.platform.security.AuthorityCache;
import io.github.xiaowuiot.env.platform.security.DataScopeResolver;
import io.github.xiaowuiot.env.platform.security.PasswordPolicy;
import io.github.xiaowuiot.env.platform.security.SecurityContexts;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;

/**
 * 用户管理。两条防越权规则：
 * <ul>
 *   <li>只能管理自己数据范围内（本组织及下级）的用户</li>
 *   <li>只能分配自己拥有的权限：角色里有自己没有的权限点就不能分给别人（防止给自己的小号提权）</li>
 * </ul>
 */
@Service
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class UserService {

    private final UserRepository users;
    private final RoleRepository roles;
    private final PasswordEncoder passwordEncoder;
    private final DataScopeResolver scopes;
    private final AuthorityCache authorities;
    private final AuthService auth;
    private final Clock clock;

    public record UserForm(@NotBlank @Size(max = 64) @Pattern(regexp = "[A-Za-z0-9_.@-]+", message = "{platform.validation.username}") String username,
                           @NotBlank @Size(max = 64) String displayName,
                           @Size(max = 64) String password,
                           @Size(max = 32) String phone,
                           @Email @Size(max = 128) String email,
                           @NotNull Long orgId,
                           Set<Long> roleIds,
                           Boolean enabled,
                           @Size(max = 255) String remark) {
    }

    public record UserView(long id, String username, String displayName, String phone, String email, long orgId,
                           Set<Long> roleIds, boolean superAdmin, boolean enabled, boolean locked,
                           Instant lastLoginAt, String lastLoginIp, Instant createdAt, String remark) {
    }

    public record UserQuery(String keyword, Long orgId, Boolean enabled) {
    }

    @Transactional(readOnly = true)
    public PageResult<UserView> page(UserQuery q, PageQuery page) {
        DataScope scope = scopes.current();
        Specification<User> spec = scope.<User>spec("orgId")
                .and(Specs.keyword(q.keyword(), "username", "displayName", "phone"))
                .and(Specs.eq("orgId", q.orgId()))
                .and(Specs.eq("enabled", q.enabled()));
        Instant now = clock.instant();
        return PageQuery.result(users.findAll(spec, page.pageable()), u -> view(u, now));
    }

    @Transactional(readOnly = true)
    public UserView get(long id) {
        return view(load(id), clock.instant());
    }

    @Transactional
    public long create(UserForm form) {
        String username = form.username().trim();
        if (users.existsByUsername(username)) {
            throw new BizException(PlatformError.USERNAME_EXISTS);
        }
        scopes.checkOrg(form.orgId());
        PasswordPolicy.check(form.password());
        User u = new User();
        u.setUsername(username);
        u.setPasswordHash(passwordEncoder.encode(form.password()));
        u.setPasswordChangedAt(clock.instant());
        apply(u, form);
        return users.save(u).getId();
    }

    @Transactional
    public void update(long id, UserForm form) {
        User u = loadManaged(id);
        scopes.checkOrg(form.orgId());
        if (!u.getUsername().equals(form.username().trim())) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.user.usernameImmutable");
        }
        boolean wasEnabled = u.isEnabled();
        apply(u, form);
        if (wasEnabled && !u.isEnabled()) {
            ensureNotSelf(id);
            auth.revokeSessions(id, -1, "DISABLED");
        }
        authorities.invalidate(id);
    }

    @Transactional
    public void resetPassword(long id, String password) {
        User u = loadManaged(id);
        PasswordPolicy.check(password);
        u.setPasswordHash(passwordEncoder.encode(password));
        u.setPasswordChangedAt(clock.instant());
        u.setFailedAttempts(0);
        u.setLockedUntil(null);
        auth.revokeSessions(id, -1, "PASSWORD_RESET");
    }

    @Transactional
    public void setEnabled(long id, boolean enabled) {
        User u = loadManaged(id);
        if (!enabled) {
            ensureNotSelf(id);
            auth.revokeSessions(id, -1, "DISABLED");
        }
        u.setEnabled(enabled);
        authorities.invalidate(id);
    }

    @Transactional
    public void unlock(long id) {
        User u = loadManaged(id);
        u.setFailedAttempts(0);
        u.setLockedUntil(null);
    }

    @Transactional
    public void delete(long id) {
        User u = loadManaged(id);
        ensureNotSelf(id);
        if (u.isSuperAdmin()) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.user.superAdminNoDelete");
        }
        auth.revokeSessions(id, -1, "DELETED");
        users.delete(u);
        authorities.invalidate(id);
    }

    private void apply(User u, UserForm form) {
        u.setDisplayName(form.displayName().trim());
        u.setPhone(form.phone());
        u.setEmail(form.email());
        u.setOrgId(form.orgId());
        u.setRemark(form.remark());
        if (form.enabled() != null) {
            u.setEnabled(form.enabled());
        }
        Set<Long> roleIds = form.roleIds() == null ? Set.of() : form.roleIds();
        if (!roleIds.equals(u.getRoleIds())) {
            checkAssignable(roleIds);
            u.setRoleIds(new HashSet<>(roleIds));
        }
    }

    /** 当前用户必须拥有这些角色里的全部权限点，才能把角色分给别人。 */
    private void checkAssignable(Set<Long> roleIds) {
        var found = roles.findAllById(roleIds);
        if (found.size() != roleIds.size()) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.user.roleNotFound");
        }
        Set<String> mine = restrictedPermissions();
        if (mine != null && found.stream().flatMap(r -> r.getPermissions().stream()).anyMatch(p -> !mine.contains(p))) {
            throw new BizException(CommonError.FORBIDDEN, Messages.get("platform.user.assignBeyondSelf"));
        }
    }

    private User load(long id) {
        User u = users.findById(id).orElseThrow(() -> BizException.notFound(Messages.get("platform.entity.user")));
        scopes.checkOrg(u.getOrgId());
        return u;
    }

    /**
     * 改密码、停用、改角色等写操作的目标：除了在数据范围内，还不能是超级管理员、权限也不能比自己多——
     * 否则重置对方密码再登录就等于拿到了对方的全部权限。
     */
    private User loadManaged(long id) {
        User u = load(id);
        Set<String> mine = restrictedPermissions();
        if (mine == null) {
            return u;
        }
        if (u.isSuperAdmin()) {
            throw new BizException(CommonError.FORBIDDEN, Messages.get("platform.user.manageSuperAdmin"));
        }
        Set<String> theirs = authorities.get(id).map(AuthorityCache.UserAuthority::permissions).orElse(Set.of());
        if (!mine.containsAll(theirs)) {
            throw new BizException(CommonError.FORBIDDEN, Messages.get("platform.user.manageHigher"));
        }
        return u;
    }

    /** 当前用户的权限点；超级管理员和后台调用不受限，返回 null。 */
    private Set<String> restrictedPermissions() {
        AuthPrincipal me = SecurityContexts.principal().orElse(null);
        if (me == null || me.superAdmin()) {
            return null;
        }
        return authorities.get(me.userId()).map(AuthorityCache.UserAuthority::permissions).orElse(Set.of());
    }

    private static void ensureNotSelf(long id) {
        if (SecurityContexts.principal().map(p -> p.userId() == id).orElse(false)) {
            throw new BizException(PlatformError.CANNOT_MODIFY_SELF);
        }
    }

    private static UserView view(User u, Instant now) {
        return new UserView(u.getId(), u.getUsername(), u.getDisplayName(), u.getPhone(), u.getEmail(), u.getOrgId(),
                Set.copyOf(u.getRoleIds()), u.isSuperAdmin(), u.isEnabled(), u.lockedAt(now), u.getLastLoginAt(),
                u.getLastLoginIp(), u.getCreatedAt(), u.getRemark());
    }
}
