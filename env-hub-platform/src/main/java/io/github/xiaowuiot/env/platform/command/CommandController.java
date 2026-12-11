package io.github.xiaowuiot.env.platform.command;

import io.github.xiaowuiot.env.core.common.ApiResponse;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.audit.Audited;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import io.github.xiaowuiot.env.platform.ledger.DauService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 命令记录和临时抓包。
 */
@Tag(name = "命令记录与抓包")
@RestController
@RequestMapping("/api/v1")
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class CommandController {

    private final CommandService service;
    private final CommandCenterService center;

    @Operation(summary = "命令记录", description = "按数采仪、站点、命令编码、状态、来源、下发时间段（ISO-8601）过滤，新的在前")
    @PreAuthorize("hasAuthority('command:view')")
    @GetMapping("/commands")
    public ApiResponse<PageResult<CommandService.CommandView>> page(CommandService.CommandQuery query,
                                                                    PageQuery page) {
        return ApiResponse.ok(service.page(query, page));
    }

    @Operation(summary = "可用命令和表单", description = "按这台数采仪的协议版本列出命令（不支持的标出原因），"
            + "每条命令的参数表单定义；专门流程的命令（赋码、换钥、改密码）标 dedicated")
    @PreAuthorize("hasAnyAuthority('command:view', 'command:send')")
    @GetMapping("/commands/catalog")
    public ApiResponse<CommandCenterService.CatalogView> catalog(@RequestParam long dauId) {
        return ApiResponse.ok(center.catalog(dauId));
    }

    @Operation(summary = "下发命令", description = "按目录校验版本、必填、范围、时间格式（ISO-8601）后下发，立即返回命令记录 ID，"
            + "结果和时间线按 ID 轮询；数采仪不在线 409，赋码、换钥、改密码 400")
    @PreAuthorize("hasAuthority('command:send')")
    @Audited(module = "command", action = "下发命令", target = "#form.auditText()")
    @PostMapping("/commands")
    public ApiResponse<DauService.CommandRef> send(@Valid @RequestBody CommandCenterService.SendForm form) {
        return ApiResponse.ok(center.send(form));
    }

    @Operation(summary = "命令记录详情", description = "带下发参数、站点和时间线（发出、重发、9011、回传数据、9012）；页面下发命令后按 ID 轮询")
    @PreAuthorize("hasAuthority('command:view')")
    @GetMapping("/commands/{id}")
    public ApiResponse<CommandService.CommandView> get(@PathVariable long id) {
        return ApiResponse.ok(service.get(id));
    }

    @Operation(summary = "开始临时抓包", description = "这台数采仪接下来收发的报文全部记下（默认 10 分钟、1000 帧，最多 10000 帧），"
            + "24 小时后清理；同一台同时只能有一个进行中的任务，已有时返回 409，data 是那个任务的 ID")
    @PreAuthorize("hasAuthority('raw:capture')")
    @Audited(module = "raw", action = "临时抓包", target = "#form.dauId()")
    @PostMapping("/raw-captures")
    public ApiResponse<Long> capture(@Valid @RequestBody CommandService.CaptureForm form) {
        return ApiResponse.ok(service.capture(form));
    }

    /** 已有进行中的抓包任务：409，data 带上那个任务的 ID，页面可以直接跳过去看 */
    @ExceptionHandler(CommandService.CaptureActiveException.class)
    ResponseEntity<ApiResponse<Long>> captureActive(CommandService.CaptureActiveException e) {
        return ResponseEntity.status(e.getError().httpStatus())
                .body(new ApiResponse<>(e.getError().code(), e.getMessage(), e.captureId()));
    }

    @Operation(summary = "抓包任务", description = "某台数采仪最近的抓包任务")
    @PreAuthorize("hasAuthority('raw:view')")
    @GetMapping("/raw-captures")
    public ApiResponse<List<CommandService.CaptureView>> captures(@RequestParam long dauId) {
        return ApiResponse.ok(service.captures(dauId));
    }

    @Operation(summary = "抓到的报文", description = "新的在前（和最近报文一致），最多 5000 帧")
    @PreAuthorize("hasAuthority('raw:view')")
    @GetMapping("/raw-captures/{id}/frames")
    public ApiResponse<List<CommandService.FrameView>> frames(@PathVariable long id) {
        return ApiResponse.ok(service.frames(id));
    }
}
