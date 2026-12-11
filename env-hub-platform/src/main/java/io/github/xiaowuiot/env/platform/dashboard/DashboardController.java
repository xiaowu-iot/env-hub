package io.github.xiaowuiot.env.platform.dashboard;

import io.github.xiaowuiot.env.core.common.ApiResponse;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.security.AccessGuard;
import io.github.xiaowuiot.env.platform.alarm.AlarmService;
import io.github.xiaowuiot.env.platform.data.DataQueryService;
import io.github.xiaowuiot.env.platform.data.DataScopes;
import io.github.xiaowuiot.env.platform.data.DauCatalog;
import io.github.xiaowuiot.env.platform.data.SiteFactors;
import io.github.xiaowuiot.env.platform.data.store.DataTables;
import io.github.xiaowuiot.env.platform.validity.ValidityProperties;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.ZoneId;

/**
 * 首页概览。
 */
@Tag(name = "首页概览")
@RestController
@RequestMapping("/api/v1/dashboard")
@ConditionalOnHubRole(HubRole.PLATFORM)
public class DashboardController {

    private final DashboardService service;

    public DashboardController(JdbcTemplate jdbc, DataTables tables, DauCatalog daus, SiteFactors siteFactors,
                               DataQueryService data, DataScopes scopes, ValidityProperties validity, Clock clock,
                               ZoneId zone, ObjectProvider<AlarmService> alarms, AccessGuard guard) {
        this.service = new DashboardService(jdbc, tables, daus, siteFactors, data, scopes, validity, clock, zone,
                () -> {
                    AlarmService a = alarms.getIfAvailable();
                    return a != null && guard.hasPermission("alarm:view") ? a.summary() : null;
                });
    }

    @Operation(summary = "概览", description = "按数据范围计数：站点、数采仪、在线率、今日小时数据到达率（逐小时）、密钥将到期、"
            + "地图站点状态、最近 10 条命令；待激活和未登记数只对不受限的用户返回；"
            + "未处理报警数、按级别、最近 10 条报警（有 alarm:view 权限时）")
    @PreAuthorize("hasAuthority('dashboard:view')")
    @GetMapping("/overview")
    public ApiResponse<DashboardService.Overview> overview() {
        return ApiResponse.ok(service.overview());
    }
}
