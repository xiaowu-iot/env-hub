package io.github.xiaowuiot.env.platform.emission;

import io.github.xiaowuiot.env.core.common.ApiResponse;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

/**
 * 排放量：按附录 D 算的小时、日排放量和日均值，和设备上报的 Cou 并列。
 */
@Tag(name = "排放量")
@RestController
@RequestMapping("/api/v1/emission")
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class EmissionController {

    private final EmissionService service;

    @Operation(summary = "站点排放量", description = "period：HOUR / DAY；一个时间点一行（新的在前），分页按时间点；"
            + "factors 按因子给计算值 calcCou、上报值 reportedCou、单位、浓度 avg、算法 method 等。"
            + "只有废水、废气站点的主要污染物和流量")
    @PreAuthorize("hasAuthority('data:view')")
    @GetMapping
    public ApiResponse<PageResult<EmissionService.EmissionRow>> page(@RequestParam long siteId,
                                                                     @RequestParam String period,
                                                                     @RequestParam Instant begin,
                                                                     @RequestParam Instant end, PageQuery page) {
        return ApiResponse.ok(service.page(siteId, period, begin, end, page));
    }
}
