package io.github.xiaowuiot.env.ai.patrol;

import io.github.xiaowuiot.env.core.common.ApiResponse;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.audit.Audited;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 运维值守：巡检报告、立即巡检、确认 / 忽略发现。不跟随 AI 总开关。
 */
@Tag(name = "运维值守")
@RestController
@RequestMapping("/api/v1/ai")
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class PatrolController {

    private final PatrolService service;

    /** @param remark 处理说明 */
    public record HandleForm(@Size(max = 255) String remark) {
    }

    @Operation(summary = "巡检报告列表", description = "新的在前；汇总按当前用户的数据范围")
    @PreAuthorize("hasAuthority('patrol:view')")
    @GetMapping("/patrol-reports")
    public ApiResponse<PageResult<PatrolService.ReportItem>> page(PageQuery page) {
        return ApiResponse.ok(service.page(page));
    }

    @Operation(summary = "巡检报告详情", description = "发现按当前用户的数据范围过滤；讲解只给不受限的用户")
    @PreAuthorize("hasAuthority('patrol:view')")
    @GetMapping("/patrol-reports/{id}")
    public ApiResponse<PatrolService.ReportView> get(@PathVariable long id) {
        return ApiResponse.ok(service.get(id));
    }

    @Operation(summary = "立即巡检", description = "按全平台采集，返回本次报告（按当前用户的数据范围过滤）")
    @PreAuthorize("hasAuthority('patrol:manage')")
    @Audited(module = "ai", action = "立即巡检")
    @PostMapping("/patrol-reports/run")
    public ApiResponse<PatrolService.ReportView> run() {
        return ApiResponse.ok(service.runNow());
    }

    @Operation(summary = "确认巡检发现")
    @PreAuthorize("hasAuthority('patrol:manage')")
    @Audited(module = "ai", action = "确认巡检发现", target = "#id")
    @PostMapping("/patrol-findings/{id}/confirm")
    public ApiResponse<PatrolService.FindingView> confirm(@PathVariable long id,
                                                          @Valid @RequestBody(required = false) HandleForm form) {
        return ApiResponse.ok(service.handle(id, true, form == null ? null : form.remark()));
    }

    @Operation(summary = "忽略巡检发现")
    @PreAuthorize("hasAuthority('patrol:manage')")
    @Audited(module = "ai", action = "忽略巡检发现", target = "#id")
    @PostMapping("/patrol-findings/{id}/ignore")
    public ApiResponse<PatrolService.FindingView> ignore(@PathVariable long id,
                                                         @Valid @RequestBody(required = false) HandleForm form) {
        return ApiResponse.ok(service.handle(id, false, form == null ? null : form.remark()));
    }
}
