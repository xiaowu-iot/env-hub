package io.github.xiaowuiot.env.platform.security;

import io.github.xiaowuiot.env.core.common.ApiResponse;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.audit.Audited;
import io.github.xiaowuiot.env.platform.web.ClientInfo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "认证", description = "登录、刷新令牌、退出、当前用户")
@RestController
@RequestMapping("/api/v1/auth")
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class AuthController {

    private final AuthService auth;

    public record LoginRequest(@NotBlank @Size(max = 64) String username, @NotBlank @Size(max = 64) String password) {
    }

    public record RefreshRequest(@NotBlank @Size(max = 128) String refreshToken) {
    }

    public record ChangePasswordRequest(@NotBlank String oldPassword, @NotBlank @Size(min = 8, max = 64) String newPassword) {
    }

    @Operation(summary = "登录", description = "连续输错 5 次锁定 15 分钟。返回访问令牌（2 小时）和刷新令牌（7 天）")
    @SecurityRequirements
    @PostMapping("/login")
    public ApiResponse<AuthService.LoginResult> login(@Valid @RequestBody LoginRequest req, HttpServletRequest request) {
        return ApiResponse.ok(auth.login(req.username().trim(), req.password(), ClientInfo.of(request)));
    }

    @Operation(summary = "刷新令牌", description = "刷新令牌一次性使用，返回新的一对令牌")
    @SecurityRequirements
    @PostMapping("/refresh")
    public ApiResponse<AuthService.TokenPair> refresh(@Valid @RequestBody RefreshRequest req, HttpServletRequest request) {
        return ApiResponse.ok(auth.refresh(req.refreshToken(), ClientInfo.of(request)));
    }

    @Operation(summary = "退出登录", description = "作废当前会话：刷新令牌和尚未过期的访问令牌都立即失效")
    @PostMapping("/logout")
    public ApiResponse<Void> logout() {
        auth.logout(SecurityContexts.requirePrincipal().sessionId());
        return ApiResponse.ok();
    }

    @Operation(summary = "当前用户", description = "用户信息和权限点列表，前端据此控制菜单和按钮")
    @GetMapping("/me")
    public ApiResponse<AuthService.CurrentUserView> me() {
        return ApiResponse.ok(auth.currentUser(SecurityContexts.requirePrincipal().userId()));
    }

    @Operation(summary = "修改自己的密码", description = "其他设备上的登录会被下线")
    @Audited(module = "auth", action = "修改密码")
    @PutMapping("/password")
    public ApiResponse<Void> changePassword(@Valid @RequestBody ChangePasswordRequest req) {
        auth.changePassword(SecurityContexts.requirePrincipal(), req.oldPassword(), req.newPassword());
        return ApiResponse.ok();
    }
}
