package io.github.xiaowuiot.env.platform.validity;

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
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

/**
 * 数据完整性：月汇总、站点日历、手动重算。
 */
@Tag(name = "数据完整性")
@RestController
@RequestMapping("/api/v1/validity")
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class ValidityController {

    private final ValidityService service;

    @Operation(summary = "各站点月汇总", description = "month 格式 YYYY-MM（业务时区）；按小时取各因子最差的状态计数，"
            + "有效率 = 有效 /（有效 + 无效 + 缺数），停运不算")
    @PreAuthorize("hasAuthority('validity:view')")
    @GetMapping("/summary")
    public ApiResponse<List<ValidityService.SummaryRow>> summary(@RequestParam String month,
                                                                 @RequestParam(required = false) String siteType,
                                                                 @RequestParam(required = false) Long orgId) {
        return ApiResponse.ok(service.summary(month, siteType, orgId));
    }

    @Operation(summary = "站点日历", description = "一个月每天 24 小时的状态：MISSING > INVALID > STOPPED > CORRECTED > VALID "
            + "取最差，还没到判定时间的 PENDING，不用算的为空；corrected 表示这一小时有修正过的值；"
            + "每天的 status 是日数据有效性（有效小时不少于应获得的 75%）")
    @PreAuthorize("hasAuthority('validity:view')")
    @GetMapping
    public ApiResponse<ValidityService.Calendar> calendar(@RequestParam long siteId, @RequestParam String month) {
        return ApiResponse.ok(service.calendar(siteId, month));
    }

    @Operation(summary = "一个小时的判定明细", description = "hour 为 ISO-8601 时间（取所在整点）；每台数采仪每个因子一行："
            + "状态、原因代码和说明、原值、修正值、数据标记")
    @PreAuthorize("hasAuthority('validity:view')")
    @GetMapping("/detail")
    public ApiResponse<List<ValidityService.DetailRow>> detail(@RequestParam long siteId, @RequestParam Instant hour) {
        return ApiResponse.ok(service.detail(siteId, hour));
    }

    @Operation(summary = "有效传输率", description = "按站点、月：传输率 = 收到 / 应传，有效率 = 有效 / 收到，"
            + "传输有效率 = 有效 / 应传（停运不算应传，修正过的算有效）；日数据按 75% 规则；details 按因子")
    @PreAuthorize("hasAuthority('validity:view')")
    @GetMapping("/rate")
    public ApiResponse<ValidityService.RateView> rate(@RequestParam long siteId, @RequestParam String month) {
        return ApiResponse.ok(service.rate(siteId, month));
    }

    @Operation(summary = "重算", description = "重算一个站点一段时间（最多 31 天）的完整性，返回改了几条")
    @PreAuthorize("hasAuthority('backfill:manage')")
    @Audited(module = "validity", action = "重算数据完整性", target = "#form.siteId()")
    @PostMapping("/recalc")
    public ApiResponse<Integer> recalc(@Valid @RequestBody ValidityService.RecalcForm form) {
        return ApiResponse.ok(service.recalc(form));
    }
}
