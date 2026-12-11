package io.github.xiaowuiot.env.platform.backfill;

import io.github.xiaowuiot.env.core.common.ApiResponse;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.audit.Audited;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 补采任务。
 */
@Tag(name = "补采")
@RestController
@RequestMapping("/api/v1/backfill")
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class BackfillController {

    private final BackfillService service;

    @Operation(summary = "建补采任务", description = "siteId 或 dauId；period：MINUTE / HOUR / DAY；hours（ISO 小时）或 "
            + "ranges[{begin,end}] 二选一。相邻的合并、按每条命令上限切块（小时 24 小时、分钟 2 小时、日 31 天），"
            + "同一时段已有排队或进行中的任务的跳过；站点下几台数采仪时按缺数的那台建。返回建成的任务 ID")
    @PreAuthorize("hasAuthority('backfill:manage')")
    @Audited(module = "backfill", action = "建补采任务", target = "#form.siteId() != null ? #form.siteId() : #form.dauId()")
    @PostMapping
    public ApiResponse<List<Long>> create(@RequestBody BackfillService.CreateForm form) {
        return ApiResponse.ok(service.create(form));
    }

    @Operation(summary = "补采任务列表", description = "新的在前")
    @PreAuthorize("hasAuthority('backfill:manage') or hasAuthority('validity:view')")
    @GetMapping("/tasks")
    public ApiResponse<PageResult<BackfillService.TaskView>> tasks(@RequestParam(required = false) Long siteId,
                                                                   @RequestParam(required = false) Long dauId,
                                                                   @RequestParam(required = false) String status,
                                                                   PageQuery page) {
        return ApiResponse.ok(service.page(siteId, dauId, status, page));
    }

    @Operation(summary = "取消任务", description = "排队或进行中的才能取消；已发出的命令不撤回")
    @PreAuthorize("hasAuthority('backfill:manage')")
    @Audited(module = "backfill", action = "取消补采任务", target = "#id")
    @PostMapping("/tasks/{id}/cancel")
    public ApiResponse<Void> cancel(@PathVariable long id) {
        service.cancel(id);
        return ApiResponse.ok();
    }

    @Operation(summary = "重试任务", description = "失败、超时、没有数据、已取消的重新排队")
    @PreAuthorize("hasAuthority('backfill:manage')")
    @Audited(module = "backfill", action = "重试补采任务", target = "#id")
    @PostMapping("/tasks/{id}/retry")
    public ApiResponse<Void> retry(@PathVariable long id) {
        service.retry(id);
        return ApiResponse.ok();
    }
}
