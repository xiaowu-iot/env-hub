package io.github.xiaowuiot.env.platform.user;

import io.github.xiaowuiot.env.core.common.ApiResponse;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.audit.Audited;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "用户与角色")
@RestController
@RequestMapping("/api/v1")
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class UserController {

    private final UserService users;
    private final RoleService roles;

    public record PasswordRequest(@NotBlank String password) {
    }

    public record EnabledRequest(boolean enabled) {
    }

    @Operation(summary = "用户列表", description = "按关键字（用户名、姓名、手机号）、组织、状态过滤")
    @PreAuthorize("hasAuthority('user:view')")
    @GetMapping("/users")
    public ApiResponse<PageResult<UserService.UserView>> page(UserService.UserQuery query, PageQuery page) {
        return ApiResponse.ok(users.page(query, page));
    }

    @Operation(summary = "用户详情")
    @PreAuthorize("hasAuthority('user:view')")
    @GetMapping("/users/{id}")
    public ApiResponse<UserService.UserView> get(@PathVariable long id) {
        return ApiResponse.ok(users.get(id));
    }

    @Operation(summary = "新增用户")
    @PreAuthorize("hasAuthority('user:manage')")
    @Audited(module = "user", action = "新增用户", target = "#form.username()")
    @PostMapping("/users")
    public ApiResponse<Long> create(@Valid @RequestBody UserService.UserForm form) {
        return ApiResponse.ok(users.create(form));
    }

    @Operation(summary = "修改用户", description = "不改密码；停用后该用户立即下线")
    @PreAuthorize("hasAuthority('user:manage')")
    @Audited(module = "user", action = "修改用户", target = "#form.username()")
    @PutMapping("/users/{id}")
    public ApiResponse<Void> update(@PathVariable long id, @Valid @RequestBody UserService.UserForm form) {
        users.update(id, form);
        return ApiResponse.ok();
    }

    @Operation(summary = "重置密码", description = "该用户所有登录会话下线")
    @PreAuthorize("hasAuthority('user:manage')")
    @Audited(module = "user", action = "重置密码", target = "#id")
    @PutMapping("/users/{id}/password")
    public ApiResponse<Void> resetPassword(@PathVariable long id, @Valid @RequestBody PasswordRequest req) {
        users.resetPassword(id, req.password());
        return ApiResponse.ok();
    }

    @Operation(summary = "启用 / 停用")
    @PreAuthorize("hasAuthority('user:manage')")
    @Audited(module = "user", action = "启用或停用用户", target = "#id + ':' + #req.enabled()")
    @PutMapping("/users/{id}/enabled")
    public ApiResponse<Void> setEnabled(@PathVariable long id, @RequestBody EnabledRequest req) {
        users.setEnabled(id, req.enabled());
        return ApiResponse.ok();
    }

    @Operation(summary = "解除登录锁定")
    @PreAuthorize("hasAuthority('user:manage')")
    @Audited(module = "user", action = "解除锁定", target = "#id")
    @PostMapping("/users/{id}/unlock")
    public ApiResponse<Void> unlock(@PathVariable long id) {
        users.unlock(id);
        return ApiResponse.ok();
    }

    @Operation(summary = "删除用户")
    @PreAuthorize("hasAuthority('user:manage')")
    @Audited(module = "user", action = "删除用户", target = "#id")
    @DeleteMapping("/users/{id}")
    public ApiResponse<Void> delete(@PathVariable long id) {
        users.delete(id);
        return ApiResponse.ok();
    }

    @Operation(summary = "角色列表")
    @PreAuthorize("hasAnyAuthority('user:view', 'role:manage')")
    @GetMapping("/roles")
    public ApiResponse<List<RoleService.RoleView>> roles() {
        return ApiResponse.ok(roles.list());
    }

    @Operation(summary = "全部权限点")
    @PreAuthorize("hasAnyAuthority('user:view', 'role:manage')")
    @GetMapping("/permissions")
    public ApiResponse<List<RoleService.PermissionView>> permissions() {
        return ApiResponse.ok(roles.permissions());
    }

    @Operation(summary = "新增角色")
    @PreAuthorize("hasAuthority('role:manage')")
    @Audited(module = "role", action = "新增角色", target = "#form.code()")
    @PostMapping("/roles")
    public ApiResponse<Long> createRole(@Valid @RequestBody RoleService.RoleForm form) {
        return ApiResponse.ok(roles.create(form));
    }

    @Operation(summary = "修改角色")
    @PreAuthorize("hasAuthority('role:manage')")
    @Audited(module = "role", action = "修改角色", target = "#form.code()")
    @PutMapping("/roles/{id}")
    public ApiResponse<Void> updateRole(@PathVariable long id, @Valid @RequestBody RoleService.RoleForm form) {
        roles.update(id, form);
        return ApiResponse.ok();
    }

    @Operation(summary = "删除角色", description = "内置角色不能删除")
    @PreAuthorize("hasAuthority('role:manage')")
    @Audited(module = "role", action = "删除角色", target = "#id")
    @DeleteMapping("/roles/{id}")
    public ApiResponse<Void> deleteRole(@PathVariable long id) {
        roles.delete(id);
        return ApiResponse.ok();
    }
}
