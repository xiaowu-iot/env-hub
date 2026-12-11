package io.github.xiaowuiot.env.platform.data;

import io.github.xiaowuiot.env.core.common.ApiResponse;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.audit.Audited;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import io.github.xiaowuiot.env.platform.data.export.DataExportService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

/**
 * 监测数据查询和导出。时间参数都是 ISO-8601（如 2026-12-11T00:00:00Z）。
 */
@Tag(name = "监测数据")
@RestController
@RequestMapping("/api/v1")
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class DataController {

    private final DataQueryService query;
    private final DataExportService export;

    @Operation(summary = "各站点最新数据", description = "每个站点一条：最近一条实时数据（没有时用最近一条分钟均值）、"
            + "超限（只对标记 N 判断，限值类型 ZS 比折算值）、站点状态 OK / OVER / FLAG / OFFLINE。siteIds 逗号分隔")
    @PreAuthorize("hasAuthority('monitor:view')")
    @GetMapping("/data/latest")
    public ApiResponse<List<DataQueryService.LatestSite>> latest(DataQueryService.LatestQuery q) {
        return ApiResponse.ok(query.latest(q));
    }

    @Operation(summary = "曲线", description = "period：RTD / MINUTE / HOUR / DAY，统计周期取均值；跨度上限实时 7 天、"
            + "分钟 31 天、小时 1 年、日 5 年；超过 2000 点按时间桶降采样（downsampled=true）")
    @PreAuthorize("hasAuthority('data:view')")
    @GetMapping("/data/series")
    public ApiResponse<DataQueryService.Series> series(@RequestParam long siteId, @RequestParam String factorCode,
                                                       @RequestParam String period, @RequestParam Instant begin,
                                                       @RequestParam Instant end,
                                                       @RequestParam(defaultValue = "false") boolean zs) {
        return ApiResponse.ok(query.series(siteId, factorCode, period, begin, end, zs));
    }

    @Operation(summary = "实时数据表", description = "按站点或数采仪（二选一），新的在前")
    @PreAuthorize("hasAuthority('data:view')")
    @GetMapping("/data/rtd")
    public ApiResponse<PageResult<DataQueryService.RtdRow>> rtd(@RequestParam(required = false) Long siteId,
                                                                @RequestParam(required = false) Long dauId,
                                                                @RequestParam Instant begin, @RequestParam Instant end,
                                                                PageQuery page) {
        return ApiResponse.ok(query.rtd(siteId, dauId, begin, end, page));
    }

    @Operation(summary = "修改历史", description = "某个统计值被覆盖前的旧值，新的在前；period：MINUTE / HOUR / DAY")
    @PreAuthorize("hasAuthority('data:view')")
    @GetMapping("/data/revisions")
    public ApiResponse<List<DataQueryService.Revision>> revisions(@RequestParam long dauId,
                                                                  @RequestParam String factorCode,
                                                                  @RequestParam String period,
                                                                  @RequestParam Instant dataTime) {
        return ApiResponse.ok(query.revisions(dauId, factorCode, period, dataTime));
    }

    @Operation(summary = "导出", description = "period：RTD / MINUTE / HOUR / DAY；format：csv / xlsx；单次最多 10 万行，"
            + "超出返回 400")
    @PreAuthorize("hasAuthority('data:export')")
    @Audited(module = "data", action = "导出监测数据", target = "#period")
    @GetMapping("/data/export")
    public void export(@RequestParam String period, @RequestParam List<Long> siteIds,
                       @RequestParam(required = false) List<String> factorCodes, @RequestParam Instant begin,
                       @RequestParam Instant end, @RequestParam(defaultValue = "csv") String format,
                       HttpServletResponse response) throws IOException {
        DataExportService.Plan plan = export.plan(period, siteIds, factorCodes, begin, end);
        boolean xlsx = "xlsx".equalsIgnoreCase(format);
        response.setContentType(xlsx ? "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                : "text/csv;charset=UTF-8");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                .filename(export.filename(plan, format), StandardCharsets.UTF_8).build().toString());
        export.write(plan, format, response.getOutputStream());
    }

    @Operation(summary = "其他数据", description = "按 CN：2013 / 2021 / 2041 / 2052 / 2062 / 2081 / 2111 等，新的在前")
    @PreAuthorize("hasAuthority('data:view')")
    @GetMapping("/data/other/{cn}")
    public ApiResponse<PageResult<DataQueryService.OtherRow>> other(@PathVariable String cn, @RequestParam long dauId,
                                                                    @RequestParam Instant begin,
                                                                    @RequestParam Instant end, PageQuery page) {
        return ApiResponse.ok(query.other(cn, dauId, begin, end, page));
    }

    @Operation(summary = "统计数据宽表", description = "period：minute / hour / day；按站点或数采仪（二选一），"
            + "一个时间点一行，分页按时间点；factorCodes 逗号分隔，不填为全部")
    @PreAuthorize("hasAuthority('data:view')")
    @GetMapping("/data/{period:minute|hour|day}")
    public ApiResponse<PageResult<DataQueryService.StatTableRow>> stat(
            @PathVariable String period, @RequestParam(required = false) Long siteId,
            @RequestParam(required = false) Long dauId, @RequestParam(required = false) List<String> factorCodes,
            @RequestParam Instant begin, @RequestParam Instant end, PageQuery page) {
        return ApiResponse.ok(query.stat(period, siteId, dauId, factorCodes, begin, end, page));
    }

    @Operation(summary = "现场机信息", description = "type：LOG 日志 / STATE 状态 / PARAM 参数 / SN 设备唯一标识，不填为全部；"
            + "i 编码按数采仪的协议版本解释")
    @PreAuthorize("hasAuthority('data:view')")
    @GetMapping("/site-info")
    public ApiResponse<PageResult<DataQueryService.SiteInfoRow>> siteInfo(
            @RequestParam long dauId, @RequestParam(required = false) String type,
            @RequestParam(required = false) Instant begin, @RequestParam(required = false) Instant end,
            PageQuery page) {
        return ApiResponse.ok(query.siteInfo(dauId, type, begin, end, page));
    }
}
