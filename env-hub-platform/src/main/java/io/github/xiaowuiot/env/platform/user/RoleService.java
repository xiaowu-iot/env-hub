package io.github.xiaowuiot.env.platform.user;

import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.common.PlatformError;
import io.github.xiaowuiot.env.platform.security.AuthPrincipal;
import io.github.xiaowuiot.env.platform.security.AuthorityCache;
import io.github.xiaowuiot.env.platform.security.DataScopeResolver;
import io.github.xiaowuiot.env.platform.security.SecurityContexts;
import jakarta.persistence.EntityManager;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 角色和权限点。内置角色可以改权限，不能删；管理员角色固定拥有全部权限，不能改。
 * 角色是全平台共用的（各组织的用户共用同一套角色），增删改只允许不受限的用户。
 */
@Service
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class RoleService {

    private final RoleRepository roles;
    private final PermissionRepository permissions;
    private final UserRepository users;
    private final AuthorityCache authorities;
    private final EntityManager em;
    private final DataScopeResolver scopes;

    public record RoleForm(@NotBlank @Size(max = 64) @Pattern(regexp = "[a-z0-9_-]+", message = "{platform.validation.roleCode}") String code,
                           @NotBlank @Size(max = 64) String name,
                           Set<String> permissions,
                           @Size(max = 255) String remark) {
    }

    public record RoleView(long id, String code, String name, boolean builtin, Set<String> permissions, String remark) {
    }

    public record PermissionView(String code, String name, String module) {
    }

    @Transactional(readOnly = true)
    public List<RoleView> list() {
        return roles.findAllByOrderByIdAsc().stream().map(RoleService::view).toList();
    }

    @Transactional(readOnly = true)
    public List<PermissionView> permissions() {
        return permissions.findAllByOrderBySortAsc().stream()
                .map(p -> new PermissionView(p.getCode(), p.getName(), p.getModule())).toList();
    }

    @Transactional
    public long create(RoleForm form) {
        scopes.requireUnrestricted();
        if (roles.existsByCode(form.code())) {
            throw new BizException(PlatformError.ROLE_CODE_EXISTS);
        }
        Role r = new Role();
        r.setCode(form.code());
        apply(r, form);
        return roles.save(r).getId();
    }

    @Transactional
    public void update(long id, RoleForm form) {
        scopes.requireUnrestricted();
        Role r = roles.findById(id).orElseThrow(() -> BizException.notFound(Messages.get("platform.entity.role")));
        if (r.getId() == Role.ADMIN_ID) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.role.adminFixed");
        }
        apply(r, form);
        authorities.invalidateAll();
    }

    @Transactional
    public void delete(long id) {
        scopes.requireUnrestricted();
        Role r = roles.findById(id).orElseThrow(() -> BizException.notFound(Messages.get("platform.entity.role")));
        if (r.isBuiltin()) {
            throw new BizException(PlatformError.ROLE_BUILTIN);
        }
        // 先解除用户上的引用（关联表没有外键，避免留下孤儿行）
        users.findIdsByRoleId(id).forEach(uid -> users.findById(uid).ifPresent(u -> u.getRoleIds().remove(id)));
        em.flush();
        roles.delete(r);
        authorities.invalidateAll();
    }

    private void apply(Role r, RoleForm form) {
        r.setName(form.name().trim());
        r.setRemark(form.remark());
        Set<String> requested = form.permissions() == null ? Set.of() : form.permissions();
        Set<String> known = permissions.findAll().stream().map(Permission::getCode).collect(Collectors.toSet());
        if (!known.containsAll(requested)) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.role.unknownPermission");
        }
        AuthPrincipal me = SecurityContexts.principal().orElse(null);
        if (me != null && !me.superAdmin()) {
            Set<String> mine = authorities.get(me.userId()).map(AuthorityCache.UserAuthority::permissions).orElse(Set.of());
            if (!mine.containsAll(requested)) {
                throw new BizException(CommonError.FORBIDDEN, Messages.get("platform.role.grantBeyondSelf"));
            }
        }
        r.setPermissions(new HashSet<>(requested));
    }

    private static RoleView view(Role r) {
        return new RoleView(r.getId(), r.getCode(), r.getName(), r.isBuiltin(), Set.copyOf(r.getPermissions()), r.getRemark());
    }
}
