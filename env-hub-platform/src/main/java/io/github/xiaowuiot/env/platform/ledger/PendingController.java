package io.github.xiaowuiot.env.platform.ledger;

import io.github.xiaowuiot.env.core.common.ApiResponse;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.audit.Audited;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 待激活（2025 联网激活）和未登记的数采仪。
 */
@Tag(name = "联网激活与未登记设备")
@RestController
@RequestMapping("/api/v1")
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class PendingController {

    private final PendingService service;

    @Operation(summary = "待激活的数采仪", description = "发了 1001、MN 为空的 2025 数采仪；conflict 表示同一硬件序号在多条连接上")
    @PreAuthorize("hasAnyAuthority('dau:view', 'dau:activate')")
    @GetMapping("/activations")
    public ApiResponse<List<PendingService.ActivationView>> activations() {
        return ApiResponse.ok(service.activations());
    }

    @Operation(summary = "赋码", description = "登记数采仪并从发 1001 的连接下发 1002，返回命令记录 ID；MN 已登记要带 reactivate，"
            + "同一硬件序号在多条连接上时返回 409")
    @PreAuthorize("hasAuthority('dau:activate')")
    @Audited(module = "dau", action = "联网激活赋码", target = "#id")
    @PostMapping("/activations/{id}/approve")
    public ApiResponse<DauService.CommandRef> approve(@PathVariable long id,
                                                      @Valid @RequestBody PendingService.ApproveForm form) {
        return ApiResponse.ok(service.approve(id, form));
    }

    @Operation(summary = "忽略待激活记录")
    @PreAuthorize("hasAuthority('dau:activate')")
    @Audited(module = "dau", action = "忽略待激活", target = "#id")
    @PostMapping("/activations/{id}/ignore")
    public ApiResponse<Void> ignoreActivation(@PathVariable long id) {
        service.ignoreActivation(id);
        return ApiResponse.ok();
    }

    @Operation(summary = "未登记的数采仪", description = "按未登记策略进了待审核列表或被拒绝的，带最近一帧")
    @PreAuthorize("hasAnyAuthority('dau:view', 'dau:activate')")
    @GetMapping("/pending-devices")
    public ApiResponse<List<PendingService.PendingView>> pending() {
        return ApiResponse.ok(service.unknown());
    }

    @Operation(summary = "登记未登记的数采仪", description = "返回数采仪 ID")
    @PreAuthorize("hasAuthority('dau:activate')")
    @Audited(module = "dau", action = "登记未登记设备", target = "#id")
    @PostMapping("/pending-devices/{id}/register")
    public ApiResponse<Long> register(@PathVariable long id, @Valid @RequestBody PendingService.RegisterForm form) {
        return ApiResponse.ok(service.register(id, form));
    }

    @Operation(summary = "忽略未登记的数采仪")
    @PreAuthorize("hasAuthority('dau:activate')")
    @Audited(module = "dau", action = "忽略未登记设备", target = "#id")
    @PostMapping("/pending-devices/{id}/ignore")
    public ApiResponse<Void> ignoreUnknown(@PathVariable long id) {
        service.ignoreUnknown(id);
        return ApiResponse.ok();
    }
}
