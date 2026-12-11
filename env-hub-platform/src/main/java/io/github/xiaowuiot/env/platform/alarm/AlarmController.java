package io.github.xiaowuiot.env.platform.alarm;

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
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

@Tag(name = "报警")
@RestController
@RequestMapping("/api/v1/alarms")
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class AlarmController {

    private final AlarmService service;

    @Operation(summary = "报警列表", description = "按产生时间倒序；status：OPEN 未处理 / ACKED 已确认 / CLOSED 已关闭；"
            + "type 见规则类型；begin、end 按产生时间（ISO-8601）")
    @PreAuthorize("hasAuthority('alarm:view')")
    @GetMapping
    public ApiResponse<PageResult<AlarmService.AlarmView>> page(@RequestParam(required = false) String status,
                                                                @RequestParam(required = false) String type,
                                                                @RequestParam(required = false) Integer level,
                                                                @RequestParam(required = false) Long siteId,
                                                                @RequestParam(required = false) Long dauId,
                                                                @RequestParam(required = false) Instant begin,
                                                                @RequestParam(required = false) Instant end,
                                                                PageQuery page) {
        return ApiResponse.ok(service.page(status, type, level, siteId, dauId, begin, end, page));
    }

    @Operation(summary = "报警统计", description = "按产生时间：按类型、按级别、按站点（前 10）")
    @PreAuthorize("hasAuthority('alarm:view')")
    @GetMapping("/stats")
    public ApiResponse<AlarmService.Stats> stats(@RequestParam(required = false) Instant begin,
                                                 @RequestParam(required = false) Instant end) {
        return ApiResponse.ok(service.stats(begin, end));
    }

    @Operation(summary = "报警详情")
    @PreAuthorize("hasAuthority('alarm:view')")
    @GetMapping("/{id}")
    public ApiResponse<AlarmService.AlarmView> get(@PathVariable long id) {
        return ApiResponse.ok(service.get(id));
    }

    @Operation(summary = "确认", description = "只能确认未处理（OPEN）的")
    @PreAuthorize("hasAuthority('alarm:handle')")
    @Audited(module = "alarm", action = "确认报警", target = "#id")
    @PostMapping("/{id}/ack")
    public ApiResponse<Void> ack(@PathVariable long id, @Valid @RequestBody(required = false)
                                 AlarmService.HandleRequest req) {
        service.ack(id, req == null ? null : req.remark());
        return ApiResponse.ok();
    }

    @Operation(summary = "关闭", description = "未处理、已确认的都能关闭；关闭后同一对象再触发会产生新的一条")
    @PreAuthorize("hasAuthority('alarm:handle')")
    @Audited(module = "alarm", action = "关闭报警", target = "#id")
    @PostMapping("/{id}/close")
    public ApiResponse<Void> close(@PathVariable long id, @Valid @RequestBody(required = false)
                                   AlarmService.HandleRequest req) {
        service.close(id, req == null ? null : req.remark());
        return ApiResponse.ok();
    }

    @Operation(summary = "批量确认", description = "一次最多 500 条；不存在、看不到、不是未处理的跳过")
    @PreAuthorize("hasAuthority('alarm:handle')")
    @Audited(module = "alarm", action = "批量确认报警", target = "#req.ids().size()")
    @PostMapping("/batch-ack")
    public ApiResponse<AlarmService.BatchResult> batchAck(@Valid @RequestBody AlarmService.BatchAckRequest req) {
        return ApiResponse.ok(service.batchAck(req.ids(), req.remark()));
    }
}
