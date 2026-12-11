package io.github.xiaowuiot.env.access.web;

import io.github.xiaowuiot.env.access.Hj212AccessService;
import io.github.xiaowuiot.env.access.activation.ActivationService;
import io.github.xiaowuiot.env.access.registry.DeviceStore;
import io.github.xiaowuiot.env.core.command.CommandGateway;
import io.github.xiaowuiot.env.core.common.ApiResponse;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.device.DeviceSession;
import io.github.xiaowuiot.env.core.device.SessionRegistry;
import io.github.xiaowuiot.env.core.security.AccessGuard;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.Collection;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 接入节点的运维接口：接入概况、在线连接、命令下发。台账（站点、数采仪、密钥、激活、未登记设备）由平台接口
 * {@code /api/v1/sites}、{@code /api/v1/daus} 等提供。
 * <p>
 * 开了平台角色时走平台登录和权限点；只开接入角色时没有用户，必须带内部令牌（{@code X-Admin-Token}）。
 */
@Tag(name = "HJ 212 接入运维")
@RestController
@RequestMapping("/api/v1/access")
@ConditionalOnHubRole(HubRole.ACCESS)
@RequiredArgsConstructor
public class AccessController {

    private static final long WAIT_SECONDS = 120;

    private final DeviceStore registry;
    private final SessionRegistry sessions;
    private final ActivationService activation;
    private final CommandGateway commands;
    private final Hj212AccessService access;
    private final AccessGuard guard;

    public record CommandForm(@NotBlank @Size(max = 24) String mn, @NotBlank @Pattern(regexp = "\\d{4}") String cn,
                              Map<String, String> params, Integer timeoutSeconds) {
    }

    /**
     * @param devices            登记数（受限用户只算自己范围内的）
     * @param connections        在线连接数（受限用户只算自己范围内的数采仪）
     * @param pending            未登记数；未登记设备没有组织，只给不受限的用户，其他为空
     * @param pendingActivations 待激活数，同上
     */
    public record Overview(int port, String unknownDevicePolicy, int devices, int connections, Integer pending,
                           Integer pendingActivations) {
    }

    @Operation(summary = "接入概况", description = "监听端口、未登记策略、登记数、在线连接数、未登记和待激活数；"
            + "受限用户的登记数、在线数只算自己范围内的，未登记、待激活数为空")
    @PreAuthorize("hasAnyAuthority('dau:view', 'dau:manage')")
    @GetMapping("/overview")
    public ApiResponse<Overview> overview() {
        if (guard.unrestricted()) {
            return ApiResponse.ok(new Overview(access.port(), access.unknownDevicePolicy().name(), registry.count(),
                    sessions.count(), registry.pending().size(), activation.pending().size()));
        }
        int online = (int) sessions.all().stream().filter(s -> guard.canAccessDevice(s.mn())).count();
        return ApiResponse.ok(new Overview(access.port(), access.unknownDevicePolicy().name(),
                registry.count(guard.orgFilter()), online, null, null));
    }

    @Operation(summary = "在线连接", description = "同一 MN 可能有多条连接；只列当前用户数据范围内的数采仪")
    @PreAuthorize("hasAnyAuthority('dau:view', 'monitor:view')")
    @GetMapping("/sessions")
    public ApiResponse<Collection<DeviceSession>> sessions() {
        return ApiResponse.ok(sessions.all().stream().filter(s -> guard.canAccessDevice(s.mn())).toList());
    }

    @Operation(summary = "下发命令", description = "等 9011 → 回包 → 9012，返回结果和回包数据（命令记录同时落库）；"
            + "数采仪不在线返回 10001")
    @PreAuthorize("hasAuthority('command:send')")
    @PostMapping("/commands")
    public ApiResponse<CommandGateway.CommandResult> send(@Valid @RequestBody CommandForm form) {
        Duration timeout = form.timeoutSeconds() == null ? null
                : Duration.ofSeconds(Math.min(600, Math.max(1, form.timeoutSeconds())));
        String mn = form.mn().trim();
        guard.checkDevice(mn);
        String operator = guard.currentUser().map(AccessGuard.CurrentUser::username).orElse("admin-token");
        CommandGateway.Submitted s = commands.submit(mn, form.cn(),
                form.params() == null ? Map.of() : form.params(), timeout,
                new CommandGateway.Origin(CommandGateway.Source.API, operator));
        return ApiResponse.ok(await(s.result()));
    }

    private static <T> T await(CompletableFuture<T> f) {
        try {
            return f.get(WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException(CommonError.UNAVAILABLE);
        } catch (TimeoutException e) {
            throw BizException.i18n(CommonError.UNAVAILABLE, "access.command.waitTimeout");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() instanceof CompletionException c && c.getCause() != null ? c.getCause()
                    : e.getCause();
            if (cause instanceof BizException b) {
                throw b;
            }
            throw BizException.i18n(CommonError.UNAVAILABLE, "access.command.failed", String.valueOf(cause.getMessage()));
        }
    }
}
