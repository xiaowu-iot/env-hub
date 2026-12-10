package io.github.xiaowuiot.env.platform.ops;

import io.github.xiaowuiot.env.core.common.ApiResponse;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.List;

@Tag(name = "平台监控")
@RestController
@RequestMapping("/api/v1/ops")
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class OpsController {

    /** 曲线最多多少个点：再多浏览器画起来也看不出区别 */
    private static final int MAX_POINTS = 360;

    private final OpsService service;
    private final OpsSampler sampler;

    @Operation(summary = "平台运行概况", description = "节点、JVM、主机、接入与媒体、推送、事件总线、数据库连接池、对外链路状态")
    @PreAuthorize("hasAuthority('ops:view')")
    @GetMapping("/overview")
    public ApiResponse<OpsService.Overview> overview() {
        return ApiResponse.ok(service.overview());
    }

    @Operation(summary = "运行指标曲线", description = "每 10 秒一个采样点，最多保留 24 小时；点多时等间隔抽取，最多 360 个")
    @PreAuthorize("hasAuthority('ops:view')")
    @GetMapping("/series")
    public ApiResponse<List<OpsSampler.Sample>> series(
            @RequestParam(defaultValue = "60") @Min(5) @Max(1440) int minutes) {
        return ApiResponse.ok(sampler.recent(Duration.ofMinutes(minutes), MAX_POINTS));
    }
}
