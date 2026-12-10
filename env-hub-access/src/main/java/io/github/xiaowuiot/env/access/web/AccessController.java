package io.github.xiaowuiot.env.access.web;

import io.github.xiaowuiot.env.access.AccessProperties.EncryptMode;
import io.github.xiaowuiot.env.access.Hj212AccessService;
import io.github.xiaowuiot.env.access.activation.ActivationService;
import io.github.xiaowuiot.env.access.registry.DeviceProfile;
import io.github.xiaowuiot.env.access.registry.DeviceRegistry;
import io.github.xiaowuiot.env.access.registry.PendingDevice;
import io.github.xiaowuiot.env.core.command.CommandGateway;
import io.github.xiaowuiot.env.core.common.ApiResponse;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.device.DeviceSession;
import io.github.xiaowuiot.env.core.device.KeyVault;
import io.github.xiaowuiot.env.core.device.SessionRegistry;
import io.github.xiaowuiot.protocol.hj212.Hj212Crypto;
import io.github.xiaowuiot.protocol.hj212.server.Hj212CommandSender;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 接入层的管理接口：数采仪登记、未登记设备、联网激活、在线会话、命令下发。
 * 台账页面和命令中心做好之前先用它联调；密钥只接收、不返回（只给指纹）。
 */
@Tag(name = "HJ 212 接入")
@RestController
@RequestMapping("/api/v1/access")
@ConditionalOnHubRole(HubRole.ACCESS)
@RequiredArgsConstructor
public class AccessController {

    private static final long WAIT_SECONDS = 120;

    private final DeviceRegistry registry;
    private final KeyVault vault;
    private final SessionRegistry sessions;
    private final ActivationService activation;
    private final CommandGateway commands;
    private final Hj212AccessService access;

    /**
     * @param key 2025 版初始密钥（16 个字符），只写不读
     */
    public record DeviceForm(@NotBlank @Size(max = 24) String mn, @Size(max = 32) String password,
                             EncryptMode encrypt, @Pattern(regexp = KEY_PATTERN) String key,
                             @Size(max = 64) String siteName) {
    }

    /** 密钥和 NewSK 一样是 C16：16 个字符，0~9、a~z、A~Z；按 ASCII 取字节作 SM4 密钥，别的字符会变成问号。 */
    static final String KEY_PATTERN = "^$|^[0-9A-Za-z]{16}$";

    /**
     * @param keyFingerprint 密钥指纹（SHA-256 前 8 位十六进制），没有登记为空
     */
    public record DeviceView(String mn, long dauId, String siteName, EncryptMode encrypt, String detectedVersion,
                             boolean autoCreated, boolean online, int connections, String keyFingerprint,
                             Instant keyExpiresAt, Instant createdAt) {
    }

    /**
     * @param reactivate MN 已经登记过时必须为 true 才覆盖（重新激活），否则拒绝
     */
    public record ApproveForm(@NotBlank @Size(max = 24) String mn, @Size(max = 32) String password,
                              EncryptMode encrypt, @Pattern(regexp = KEY_PATTERN) String key,
                              @Size(max = 64) String siteName, Boolean reactivate) {
    }

    public record ActivationResult(String mn, boolean success, int qnRtn, Integer exeRtn) {
    }

    public record CommandForm(@NotBlank @Size(max = 24) String mn, @NotBlank @Pattern(regexp = "\\d{4}") String cn,
                              Map<String, String> params, Integer timeoutSeconds) {
    }

    public record Overview(int port, String unknownDevicePolicy, int devices, int connections, int pending,
                           int pendingActivations) {
    }

    @Operation(summary = "接入概况", description = "监听端口、未登记策略、登记数、在线连接数、待审核和待激活数")
    @PreAuthorize("hasAnyAuthority('dau:view', 'dau:manage')")
    @GetMapping("/overview")
    public ApiResponse<Overview> overview() {
        return ApiResponse.ok(new Overview(access.port(), access.unknownDevicePolicy().name(), registry.all().size(),
                sessions.count(), registry.pending().size(), activation.pending().size()));
    }

    @Operation(summary = "登记的数采仪", description = "台账落库之前的内存登记，含配置里预先登记的和自动建档的")
    @PreAuthorize("hasAnyAuthority('dau:view', 'dau:manage')")
    @GetMapping("/devices")
    public ApiResponse<List<DeviceView>> devices() {
        return ApiResponse.ok(registry.all().stream().map(this::view).toList());
    }

    @Operation(summary = "登记数采仪", description = "同一 MN 再次登记就是修改；带 key 时登记为初始密钥（2025 加密）")
    @PreAuthorize("hasAuthority('dau:manage')")
    @PostMapping("/devices")
    public ApiResponse<DeviceView> register(@Valid @RequestBody DeviceForm form) {
        String key = blankToNull(form.key());
        EncryptMode mode = form.encrypt() != null ? form.encrypt() : key != null ? EncryptMode.REQUIRED : EncryptMode.NONE;
        if (mode == EncryptMode.REQUIRED && key == null && vault.keys(form.mn().trim()).isEmpty()) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "access.device.keyRequired");
        }
        DeviceProfile p = registry.register(form.mn().trim(), blankToNull(form.password()), mode,
                blankToNull(form.siteName()), false);
        if (key != null) {
            vault.put(p.mn(), key, null);
        }
        return ApiResponse.ok(view(p));
    }

    @Operation(summary = "删除登记", description = "在线的连接一并断开")
    @PreAuthorize("hasAuthority('dau:manage')")
    @DeleteMapping("/devices/{mn}")
    public ApiResponse<Void> remove(@PathVariable String mn) {
        if (!registry.remove(mn)) {
            throw BizException.notFound(mn);
        }
        vault.remove(mn);
        sessions.disconnect(mn, "登记已删除");
        return ApiResponse.ok();
    }

    @Operation(summary = "生成一把随机密钥", description = "16 个字符，给登记初始密钥时用")
    @PreAuthorize("hasAuthority('dau:manage')")
    @GetMapping("/keys/random")
    public ApiResponse<String> randomKey() {
        return ApiResponse.ok(Hj212Crypto.newKey());
    }

    @Operation(summary = "未登记的数采仪", description = "按未登记策略进了待审核列表或被拒绝的")
    @PreAuthorize("hasAnyAuthority('dau:view', 'dau:activate')")
    @GetMapping("/pending-devices")
    public ApiResponse<List<PendingDevice>> pending() {
        return ApiResponse.ok(registry.pending());
    }

    @Operation(summary = "待激活的数采仪", description = "2025 版 MN 为空、发了 1001 的数采仪（已断开的不列）")
    @PreAuthorize("hasAnyAuthority('dau:view', 'dau:activate')")
    @GetMapping("/activations")
    public ApiResponse<List<ActivationService.PendingActivation>> activations() {
        return ApiResponse.ok(activation.pending());
    }

    @Operation(summary = "联网激活：赋码", description = "登记新 MN，从原连接下发 1002，等现场机 9012，成功后登记初始密钥；"
            + "失败时登记恢复原样。MN 已登记时要带 reactivate=true；同一硬件序号出现在多条连接上时拒绝")
    @PreAuthorize("hasAuthority('dau:activate')")
    @PostMapping("/activations/{hardwareSn}/approve")
    public ApiResponse<ActivationResult> approve(@PathVariable String hardwareSn, @Valid @RequestBody ApproveForm form) {
        Hj212CommandSender.Result r = await(activation.approve(hardwareSn, new ActivationService.Approval(
                form.mn().trim(), blankToNull(form.password()), form.encrypt(), blankToNull(form.key()),
                blankToNull(form.siteName()), Boolean.TRUE.equals(form.reactivate()))));
        return ApiResponse.ok(new ActivationResult(form.mn().trim(), r.isSuccess(), r.qnRtn, r.exeRtn));
    }

    @Operation(summary = "在线连接", description = "同一 MN 可能有多条连接")
    @PreAuthorize("hasAnyAuthority('dau:view', 'monitor:view')")
    @GetMapping("/sessions")
    public ApiResponse<Collection<DeviceSession>> sessions() {
        return ApiResponse.ok(sessions.all());
    }

    @Operation(summary = "下发命令", description = "等 9011 → 回包 → 9012，返回结果和回包数据；数采仪不在线返回 10001")
    @PreAuthorize("hasAuthority('command:send')")
    @PostMapping("/commands")
    public ApiResponse<CommandGateway.CommandResult> send(@Valid @RequestBody CommandForm form) {
        Duration timeout = form.timeoutSeconds() == null ? CommandGateway.DEFAULT_TIMEOUT
                : Duration.ofSeconds(Math.min(600, Math.max(1, form.timeoutSeconds())));
        return ApiResponse.ok(await(commands.send(form.mn().trim(), form.cn(),
                form.params() == null ? Map.of() : form.params(), timeout)));
    }

    private DeviceView view(DeviceProfile p) {
        var key = vault.info(p.mn());
        int connections = sessions.find(p.mn()).size();
        return new DeviceView(p.mn(), p.dauId(), p.siteName(), p.encrypt(), p.detectedVersion(), p.autoCreated(),
                connections > 0, connections, key.map(KeyVault.KeyInfo::fingerprint).orElse(null),
                key.map(KeyVault.KeyInfo::expiresAt).orElse(null), p.createdAt());
    }

    private static <T> T await(java.util.concurrent.CompletableFuture<T> f) {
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

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
