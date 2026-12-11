package io.github.xiaowuiot.env.integration.openapi;

import io.github.xiaowuiot.env.core.command.CommandGateway;
import io.github.xiaowuiot.env.core.common.ApiResponse;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.integration.IntegrationError;
import io.github.xiaowuiot.env.platform.audit.Audited;
import io.github.xiaowuiot.env.platform.command.CommandCenterService;
import io.github.xiaowuiot.env.platform.command.CommandService;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import io.github.xiaowuiot.env.platform.data.DataQueryService;
import io.github.xiaowuiot.env.platform.ledger.Dau;
import io.github.xiaowuiot.env.platform.ledger.DauRepository;
import io.github.xiaowuiot.env.platform.ledger.DauService;
import io.github.xiaowuiot.env.platform.ledger.SiteService;
import io.github.xiaowuiot.env.platform.validity.ValidityService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 开放接口 v1：给第三方系统（行业应用、上级系统、Agent）用。令牌在拦截器里校验，数据范围是令牌的组织及下级，
 * 查询全部复用后台的查询服务（同样的数据范围过滤）。返回结构和后台接口一样用 {@code ApiResponse}，时间一律 ISO-8601。
 */
@Tag(name = "开放接口", description = "令牌（eho_ 开头）放在 Authorization: Bearer 或 X-Api-Token 头；只读令牌能查，指令令牌还能下发命令")
@SecurityRequirement(name = OpenApiWebConfiguration.OPEN_TOKEN)
@RestController
@RequestMapping("/open/v1")
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class OpenApiController {

    private static final Set<String> PERIODS = Set.of("rtd", "minute", "hour", "day");

    private final SiteService sites;
    private final DauService daus;
    private final DauRepository dauRepository;
    private final DataQueryService data;
    private final ValidityService validity;
    private final CommandCenterService commandCenter;
    private final CommandService commands;
    private final ObjectProvider<OpenAlarmSource> alarms;

    /**
     * 站点。
     *
     * @param siteType WASTEWATER 废水、WASTEGAS 废气、AIR 环境空气、WATER 地表水、NOISE 噪声、DUST 扬尘、OTHER
     * @param online   有数采仪在线
     */
    public record OpenSite(long id, long orgId, String orgName, String name, String code, String siteType, String st,
                           BigDecimal lng, BigDecimal lat, String address, String permitNo, long dauCount,
                           boolean online) {
    }

    /**
     * 数采仪。
     *
     * @param protocolVersion 登记的协议版本：AUTO / 2005 / 2017 / 2025
     * @param detectedVersion 首包识别到的版本
     * @param status          ACTIVE / DISABLED / PENDING_ACTIVATION
     */
    public record OpenDau(long id, Long siteId, String siteName, String mn, String protocolVersion,
                          String detectedVersion, String encryptMode, String status, boolean online, Instant lastSeen,
                          Instant keyExpiresAt) {
    }

    /**
     * 下发命令。
     *
     * @param dauId      数采仪 ID，和 mn 二选一（都给时以 dauId 为准）
     * @param mn         数采仪编码
     * @param cn         命令编码，可用的命令和参数见后台「命令中心」的命令目录（按数采仪的协议版本）
     * @param params     参数：字段名 → 值；时间用 ISO-8601（带时区）
     * @param timeoutSec 收到 9011 之后多久没有回包算超时，空表示用接入配置
     */
    public record OpenCommandForm(Long dauId, @Size(max = 24) String mn, @NotNull @Pattern(regexp = "\\d{4}") String cn,
                                  Map<String, Object> params, @Min(1) @Max(600) Integer timeoutSec) {

        /** 审计里记的：密码类参数打码。 */
        public String auditText() {
            Map<String, Object> shown = new TreeMap<>();
            if (params != null) {
                params.forEach((k, v) -> shown.put(k, secret(k) ? "******" : v));
            }
            return (dauId != null ? "dauId=" + dauId : "MN=" + mn) + " CN=" + cn + " " + shown;
        }

        @Override
        public String toString() {
            return "OpenCommandForm[" + auditText() + "]";
        }

        private static boolean secret(String key) {
            String k = key == null ? "" : key.toLowerCase(Locale.ROOT);
            return k.contains("pw") || k.contains("sk") || k.contains("password") || k.contains("secret");
        }
    }

    /** @param commandId 命令记录 ID，按 {@code GET /open/v1/commands/{id}} 查结果 */
    public record OpenCommandRef(Long commandId) {
    }

    // ======================= 台账 =======================

    @Operation(summary = "站点列表", description = "令牌可见范围内的站点；keyword 匹配名称、编号、地址、排污许可证编号")
    @GetMapping("/sites")
    public ApiResponse<PageResult<OpenSite>> sites(@RequestParam(required = false) String keyword,
                                                   @RequestParam(required = false) String siteType, PageQuery page) {
        return ApiResponse.ok(sites.page(new SiteService.SiteQuery(keyword, siteType, null), page)
                .map(s -> new OpenSite(s.id(), s.orgId(), s.orgName(), s.name(), s.code(), s.siteType(), s.st(),
                        s.lng(), s.lat(), s.address(), s.permitNo(), s.dauCount(), s.online())));
    }

    @Operation(summary = "数采仪列表", description = "令牌可见范围内的数采仪；可按站点过滤，keyword 匹配 MN")
    @GetMapping("/daus")
    public ApiResponse<PageResult<OpenDau>> daus(@RequestParam(required = false) Long siteId,
                                                 @RequestParam(required = false) String keyword, PageQuery page) {
        return ApiResponse.ok(daus.page(new DauService.DauQuery(keyword, siteId, null, null, null), page)
                .map(d -> new OpenDau(d.id(), d.siteId(), d.siteName(), d.mn(), d.protocolVersion(),
                        d.detectedVersion(), d.encryptMode(), d.status(), d.online(), d.lastSeen(),
                        d.keyExpiresAt())));
    }

    // ======================= 监测数据 =======================

    @Operation(summary = "各站点最新数据", description = "每个站点一条：最近一条实时数据（没有时用最近一条分钟均值）、超限判断、"
            + "站点状态 OK / OVER / FLAG / OFFLINE。siteIds 逗号分隔，不填为令牌可见的全部站点")
    @GetMapping("/data/latest")
    public ApiResponse<List<DataQueryService.LatestSite>> latest(@RequestParam(required = false) List<Long> siteIds) {
        return ApiResponse.ok(data.latest(new DataQueryService.LatestQuery(siteIds, null, null, null)));
    }

    @Operation(summary = "历史数据", description = """
            period：rtd 实时 / minute 分钟 / hour 小时 / day 日。时间 ISO-8601，跨度上限实时 7 天、分钟 31 天、小时 1 年、日 5 年。
            rtd 每条报文一行（values 是 因子 → 字段 → 原样字符串）；统计数据每个时间点一行（factors 是 因子 → 最小、平均、最大、
            累计、折算值、标记）。新的在前；factorCodes 逗号分隔，不填为全部。""")
    @GetMapping("/data/{period}")
    public ApiResponse<PageResult<?>> history(
            @Parameter(description = "rtd / minute / hour / day") @PathVariable String period,
            @RequestParam long siteId, @RequestParam(required = false) List<String> factorCodes,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant begin,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant end, PageQuery page) {
        String p = period.toLowerCase(Locale.ROOT);
        if (!PERIODS.contains(p)) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "openapi.data.badPeriod", period);
        }
        if (p.equals("rtd")) {
            PageResult<DataQueryService.RtdRow> rows = data.rtd(siteId, null, begin, end, page);
            if (factorCodes == null || factorCodes.isEmpty()) {
                return ApiResponse.ok(rows);
            }
            Set<String> wanted = Set.copyOf(factorCodes);
            return ApiResponse.ok(rows.map(r -> {
                Map<String, Map<String, String>> v = new LinkedHashMap<>();
                r.values().forEach((code, fields) -> {
                    if (wanted.contains(code)) {
                        v.put(code, fields);
                    }
                });
                return new DataQueryService.RtdRow(r.dataTime(), r.receivedAt(), r.dauId(), r.mn(), r.refill(), v);
            }));
        }
        return ApiResponse.ok(data.stat(p, siteId, null, factorCodes, begin, end, page));
    }

    @Operation(summary = "数据完整性日历", description = "一个站点一个月每天 24 小时的状态（VALID / INVALID / MISSING / "
            + "STOPPED，还没到判定时间的 PENDING）；month 格式 YYYY-MM（平台业务时区）")
    @GetMapping("/validity")
    public ApiResponse<ValidityService.Calendar> validity(@RequestParam long siteId, @RequestParam String month) {
        return ApiResponse.ok(validity.calendar(siteId, month));
    }

    // ======================= 报警 =======================

    @Operation(summary = "报警列表", description = "令牌可见范围内的报警，新的在前；status：OPEN / ACKED / CLOSED，"
            + "begin / end 按首次发生时间（ISO-8601）")
    @GetMapping("/alarms")
    public ApiResponse<PageResult<?>> alarms(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant begin,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant end,
            PageQuery page) {
        OpenAlarmSource source = alarms.getIfAvailable();
        if (source == null) {
            throw new BizException(CommonError.UNAVAILABLE, Messages.get("openapi.alarm.unavailable"));
        }
        return ApiResponse.ok(source.page(status == null || status.isBlank() ? null : status.trim().toUpperCase(Locale.ROOT),
                begin, end, page.page(), page.size()));
    }

    // ======================= 命令 =======================

    @Operation(summary = "下发命令", description = """
            需要令牌有指令权限（COMMAND）。按数采仪的协议版本校验命令和参数（同后台命令中心）；赋码、换钥、改密码这类
            要走专门流程的命令不能从这里下发。立即返回命令记录 ID，结果按 ID 查。数采仪不在线返回 409。
            例：{"mn":"88888880000001","cn":"2061","params":{"BeginTime":"2026-12-11T00:00:00+08:00","EndTime":"2026-12-11T06:00:00+08:00"}}""")
    @Audited(module = "openapi", action = "开放接口下发命令", target = "#form.auditText()")
    @PostMapping("/commands")
    public ApiResponse<OpenCommandRef> send(@Valid @RequestBody OpenCommandForm form, HttpServletRequest request) {
        if (!OpenApiInterceptor.client(request).canSendCommand()) {
            throw new BizException(IntegrationError.OPEN_SCOPE_DENIED);
        }
        long dauId = form.dauId() != null ? form.dauId() : dauIdByMn(form.mn());
        DauService.CommandRef ref = commandCenter.send(new CommandCenterService.SendForm(dauId, form.cn(),
                form.params(), form.timeoutSec()), CommandGateway.Source.API);
        return ApiResponse.ok(new OpenCommandRef(ref.commandId()));
    }

    @Operation(summary = "命令结果", description = "状态 SENT / ACCEPTED / REJECTED / RECEIVING / SUCCESS / NO_DATA / FAILED / "
            + "TIMEOUT，带下发参数（密码类已打码）、应答和时间线")
    @GetMapping("/commands/{id}")
    public ApiResponse<CommandService.CommandView> command(@PathVariable long id) {
        return ApiResponse.ok(commands.get(id));
    }

    /** 按 MN 找数采仪；不存在和不在令牌范围内一样回 404，不暴露别的组织的设备。 */
    private long dauIdByMn(String mn) {
        if (mn == null || mn.isBlank()) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "openapi.command.dauRequired");
        }
        Dau d = dauRepository.findByMn(mn.trim()).orElseThrow(() -> BizException.notFound(
                Messages.get("platform.entity.dau")));
        try {
            daus.get(d.getId());
        } catch (BizException e) {
            throw BizException.notFound(Messages.get("platform.entity.dau"));
        }
        return d.getId();
    }
}
