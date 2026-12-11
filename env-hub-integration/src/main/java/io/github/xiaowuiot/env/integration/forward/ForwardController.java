package io.github.xiaowuiot.env.integration.forward;

import io.github.xiaowuiot.env.core.common.ApiResponse;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.audit.Audited;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * HJ 212 转发：把数采仪的数据转给上级 HJ 212 平台（原样透传，或换 MN / 密码、按目标版本重组、用上级密钥加密）。
 */
@Tag(name = "HJ 212 转发", description = "上级平台、转发绑定、转发队列、补发")
@RestController
@RequestMapping("/api/v1/forward")
@ConditionalOnHubRole(HubRole.INTEGRATION)
@RequiredArgsConstructor
public class ForwardController {

    private static final String VIEW = "hasAnyAuthority('forward:view', 'forward:manage')";
    private static final String MANAGE = "hasAuthority('forward:manage')";

    private final ForwardAdminService service;

    // ---------------- 上级平台 ----------------

    @Operation(summary = "上级平台列表", description = "含链路状态、积压、今日发送 / 失败")
    @PreAuthorize(VIEW)
    @GetMapping("/targets")
    public ApiResponse<List<ForwardAdminService.TargetView>> targets() {
        return ApiResponse.ok(service.listTargets());
    }

    @Operation(summary = "上级平台详情")
    @PreAuthorize(VIEW)
    @GetMapping("/targets/{id}")
    public ApiResponse<ForwardAdminService.TargetView> target(@PathVariable long id) {
        return ApiResponse.ok(service.getTarget(id));
    }

    @Operation(summary = "新增上级平台", description = "保存后立即按绑定建立连接")
    @PreAuthorize(MANAGE)
    @Audited(module = "forward", action = "新增上级平台", target = "#form.name()")
    @PostMapping("/targets")
    public ApiResponse<ForwardAdminService.TargetView> create(@Valid @RequestBody ForwardAdminService.TargetForm form) {
        return ApiResponse.ok(service.createTarget(form));
    }

    @Operation(summary = "修改上级平台", description = "保存后连接重建；队列里没发完的照常发")
    @PreAuthorize(MANAGE)
    @Audited(module = "forward", action = "修改上级平台", target = "#form.name()")
    @PutMapping("/targets/{id}")
    public ApiResponse<ForwardAdminService.TargetView> update(@PathVariable long id,
                                                              @Valid @RequestBody ForwardAdminService.TargetForm form) {
        return ApiResponse.ok(service.updateTarget(id, form));
    }

    @Operation(summary = "删除上级平台", description = "连同它的绑定和转发队列")
    @PreAuthorize(MANAGE)
    @Audited(module = "forward", action = "删除上级平台", target = "#id")
    @DeleteMapping("/targets/{id}")
    public ApiResponse<Void> delete(@PathVariable long id) {
        service.deleteTarget(id);
        return ApiResponse.ok();
    }

    @Operation(summary = "连通测试", description = "另建一条连接；2025 版有绑定时发一条 9015 心跳（要求应答）等 9013，"
            + "2017 版只测能不能连上（不发测试数据，免得进上级的库）")
    @PreAuthorize(MANAGE)
    @PostMapping("/targets/{id}/test")
    public ApiResponse<LinkTester.Result> test(@PathVariable long id) {
        return ApiResponse.ok(service.test(id));
    }

    @Operation(summary = "按时间段补发", description = "只有重组能补发：从本地库读数据重新组包进队，2025 目标带 RF=1")
    @PreAuthorize(MANAGE)
    @Audited(module = "forward", action = "按时间段补发", target = "#id")
    @PostMapping("/targets/{id}/replay")
    public ApiResponse<ForwardAdminService.ReplayResult> replay(@PathVariable long id,
                                                                @Valid @RequestBody ForwardAdminService.ReplayForm form) {
        return ApiResponse.ok(service.replay(id, form));
    }

    @Operation(summary = "链路汇总", description = "首页、平台监控用")
    @PreAuthorize(VIEW)
    @GetMapping("/summary")
    public ApiResponse<List<ForwardAdminService.Summary>> summary() {
        return ApiResponse.ok(service.summary());
    }

    // ---------------- 绑定 ----------------

    @Operation(summary = "转发绑定列表", description = "按数据范围过滤；上级密码、密钥不返回，只给有没有密码和密钥指纹")
    @PreAuthorize(VIEW)
    @GetMapping("/bindings")
    public ApiResponse<List<ForwardAdminService.BindingView>> bindings(@RequestParam(required = false) Long targetId,
                                                                       @RequestParam(required = false) Long dauId) {
        return ApiResponse.ok(service.listBindings(targetId, dauId));
    }

    @Operation(summary = "转发绑定详情")
    @PreAuthorize(VIEW)
    @GetMapping("/bindings/{id}")
    public ApiResponse<ForwardAdminService.BindingView> binding(@PathVariable long id) {
        return ApiResponse.ok(service.getBinding(id));
    }

    @Operation(summary = "新增转发绑定")
    @PreAuthorize(MANAGE)
    @Audited(module = "forward", action = "新增转发绑定", target = "#form.dauId()")
    @PostMapping("/bindings")
    public ApiResponse<ForwardAdminService.BindingView> createBinding(
            @Valid @RequestBody ForwardAdminService.BindingForm form) {
        return ApiResponse.ok(service.createBinding(form));
    }

    @Operation(summary = "修改转发绑定", description = "upstreamPassword、upstreamKey 不传表示不改，传空字符串表示清除")
    @PreAuthorize(MANAGE)
    @Audited(module = "forward", action = "修改转发绑定", target = "#id")
    @PutMapping("/bindings/{id}")
    public ApiResponse<ForwardAdminService.BindingView> updateBinding(
            @PathVariable long id, @Valid @RequestBody ForwardAdminService.BindingForm form) {
        return ApiResponse.ok(service.updateBinding(id, form));
    }

    @Operation(summary = "删除转发绑定", description = "连同它在队列里的记录")
    @PreAuthorize(MANAGE)
    @Audited(module = "forward", action = "删除转发绑定", target = "#id")
    @DeleteMapping("/bindings/{id}")
    public ApiResponse<Void> deleteBinding(@PathVariable long id) {
        service.deleteBinding(id);
        return ApiResponse.ok();
    }

    // ---------------- 转发队列 ----------------

    @Operation(summary = "转发队列", description = "status：PENDING 积压 / SENT 已发送 / ACKED 已确认 / FAILED 失败待重试 / DEAD 死信")
    @PreAuthorize(VIEW)
    @GetMapping("/outbox")
    public ApiResponse<PageResult<ForwardAdminService.OutboxView>> outbox(
            @RequestParam(required = false) Long targetId, @RequestParam(required = false) String status,
            @RequestParam(required = false) Long dauId, PageQuery page) {
        return ApiResponse.ok(service.outbox(targetId, status, dauId, page));
    }

    @Operation(summary = "转发队列按状态计数", description = "返回 {PENDING, SENT, ACKED, FAILED, DEAD} 各多少条，"
            + "可按上级平台、数采仪过滤，按数据范围统计，没有的为 0")
    @PreAuthorize(VIEW)
    @GetMapping("/outbox/counts")
    public ApiResponse<Map<String, Long>> outboxCounts(@RequestParam(required = false) Long targetId,
                                                       @RequestParam(required = false) Long dauId) {
        return ApiResponse.ok(service.outboxCounts(targetId, dauId));
    }

    @Operation(summary = "转发队列的一条", description = "含待发的数据段明文（访问密码打码）")
    @PreAuthorize(VIEW)
    @GetMapping("/outbox/{id}")
    public ApiResponse<ForwardAdminService.OutboxDetail> outboxDetail(@PathVariable long id) {
        return ApiResponse.ok(service.outboxDetail(id));
    }

    @Operation(summary = "重发", description = "放回积压、失败次数清零，按补发处理")
    @PreAuthorize(MANAGE)
    @Audited(module = "forward", action = "重发转发记录", target = "#id")
    @PostMapping("/outbox/{id}/retry")
    public ApiResponse<Void> retry(@PathVariable long id) {
        service.retry(id);
        return ApiResponse.ok();
    }
}
