package io.github.xiaowuiot.env.ai.assist.anomaly;

import io.github.xiaowuiot.env.ai.assist.AiNarrator;
import io.github.xiaowuiot.env.ai.assist.DiagnosisStore;
import io.github.xiaowuiot.env.ai.assist.Narration;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.common.DbTimes;
import io.github.xiaowuiot.env.platform.common.SqlConditions;
import io.github.xiaowuiot.env.platform.data.DataQueryService;
import io.github.xiaowuiot.env.platform.data.DataScopes;
import io.github.xiaowuiot.env.platform.data.DauCatalog;
import io.github.xiaowuiot.env.platform.data.Periods;
import io.github.xiaowuiot.env.platform.data.store.DataTables;
import io.github.xiaowuiot.env.platform.ledger.Site;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 数据异常研判：取这个因子在这段时间的数据、同站的工况参数（流量、氧含量、温度……）、现场机信息（3020 的工作状态、报警、日志）
 * 和仪表量程，用规则（{@link AnomalyRules}）给出是仪器问题还是真实排放变化的倾向和依据，再交给 {@link AiNarrator} 讲成人话。
 */
@Service
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class AnomalyService {

    /** 同站参考的工况参数：废水流量、废气流量、流速、烟温、烟压、湿度、氧含量 */
    static final List<String> REFERENCES = List.of("w00000", "a00000", "a01011", "a01012", "a01013", "a01014",
            "a19001");
    /** 自动选周期：一天以内看分钟数据，两个月以内看小时数据，再长看日数据（点数控制在曲线不降采样的范围） */
    static final Duration MINUTE_SPAN = Duration.ofDays(1);
    static final Duration HOUR_SPAN = Duration.ofDays(60);

    private final DataQueryService data;
    private final DataScopes scopes;
    private final DauCatalog daus;
    private final JdbcTemplate jdbc;
    private final AiNarrator narrator;
    private final DiagnosisStore store;
    private final ZoneId zone;

    /**
     * @param period RTD / MINUTE / HOUR / DAY，空表示按时间跨度自动选
     */
    public record Request(Long siteId, String factorCode, Instant begin, Instant end, String period) {
    }

    /**
     * @param id               存档 ID
     * @param tendency         INSTRUMENT 仪器问题 / PROCESS 真实排放变化 / UNCERTAIN 不确定
     * @param verdict          一句话结论
     * @param reasons          倾向的理由：每条站在哪一边
     * @param evidence         依据：异常时段、标记、现场机信息、相关性
     * @param episodes         找到的异常段
     * @param stats            统计：点数、中位数、最小、最大、非有效标记数、两边得分
     * @param narrative        讲解：配了模型是模型讲的，否则是规则拼的一段话
     */
    public record Result(long id, long siteId, String siteName, String factorCode, String factorName, String unit,
                         String period, Instant begin, Instant end, AnomalyRules.Tendency tendency, String verdict,
                         List<AnomalyRules.Reason> reasons, List<String> evidence, List<AnomalyRules.Episode> episodes,
                         Map<String, Object> stats, String narrative, boolean narrativeByModel) {
    }

    public Result analyze(Request req) {
        if (req.siteId() == null || req.factorCode() == null || req.factorCode().isBlank()
                || req.factorCode().length() > 16) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "ai.anomaly.targetRequired");
        }
        String code = req.factorCode().trim();
        Periods.check(req.begin(), req.end(), Periods.maxSpan(DataTables.Kind.DAY));
        Site site = scopes.site(req.siteId());
        String period = req.period() == null || req.period().isBlank() ? auto(req.begin(), req.end())
                : Periods.parse(req.period()).name();
        DataQueryService.Series series = data.series(site.getId(), code, period, req.begin(), req.end(), false);
        if (series.points().isEmpty() && (req.period() == null || req.period().isBlank()) && "MINUTE".equals(period)) {
            // 只传实时和小时数据的站：退到小时数据
            period = "HOUR";
            series = data.series(site.getId(), code, period, req.begin(), req.end(), false);
        }
        String p = period;
        Map<String, List<AnomalyRules.Point>> refs = new LinkedHashMap<>();
        for (String ref : REFERENCES) {
            if (ref.equals(code)) {
                continue;
            }
            List<AnomalyRules.Point> pts = points(data.series(site.getId(), ref, p, req.begin(), req.end(), false));
            if (!pts.isEmpty()) {
                refs.put(ref, pts);
            }
        }
        List<DauCatalog.DauInfo> ds = daus.bySites(List.of(site.getId()));
        int version = ds.isEmpty() ? DauCatalog.versionCode(null) : ds.getFirst().versionCode();
        List<Long> ids = ds.stream().map(DauCatalog.DauInfo::id).toList();
        AnomalyRules.Facts facts = new AnomalyRules.Facts(site.getId(), code, series.name(), series.unit(), p, version,
                req.begin(), req.end(), points(series), refs, siteInfo(ids, req.begin(), req.end()),
                range(ids, code, true), range(ids, code, false));
        AnomalyRules.Result r = AnomalyRules.analyze(facts, zone);
        String name = series.name() == null ? code : series.name();
        String verdict = Messages.get("ai.anomaly.verdict." + r.tendency().name(), name);
        Narration n = Narration.of(narrator, AiNarrator.ANOMALY, Map.of("site", site.getName(), "factor", name,
                        "period", p, "verdict", verdict, "result", r), Messages.locale(),
                () -> ruleText(verdict, r));
        Result draft = new Result(0, site.getId(), site.getName(), code, series.name(), series.unit(), p, req.begin(),
                req.end(), r.tendency(), verdict, r.reasons(), r.evidence(), r.episodes(), r.stats(), n.text(),
                n.byModel());
        long id = store.save(DiagnosisStore.ANOMALY, ids.size() == 1 ? ids.getFirst() : null, site.getId(),
                site.getOrgId(), code, r.tendency().name(), verdict, draft, n.text(), n.byModel());
        return new Result(id, draft.siteId(), draft.siteName(), code, draft.factorName(), draft.unit(), p, req.begin(),
                req.end(), r.tendency(), verdict, r.reasons(), r.evidence(), r.episodes(), r.stats(), n.text(),
                n.byModel());
    }

    static String auto(Instant begin, Instant end) {
        Duration span = Duration.between(begin, end);
        return span.compareTo(MINUTE_SPAN) <= 0 ? "MINUTE" : span.compareTo(HOUR_SPAN) <= 0 ? "HOUR" : "DAY";
    }

    /** 没有模型时的讲解：结论一句，再列理由。 */
    static String ruleText(String verdict, AnomalyRules.Result r) {
        StringBuilder sb = new StringBuilder(verdict);
        int i = 1;
        for (AnomalyRules.Reason reason : r.reasons()) {
            sb.append('\n').append(i++).append(". ").append(reason.message());
        }
        return sb.toString();
    }

    private static List<AnomalyRules.Point> points(DataQueryService.Series s) {
        return s.points().stream().map(x -> new AnomalyRules.Point(x.t(), x.v() == null ? null : x.v().doubleValue(),
                x.flag())).toList();
    }

    /** 现场机信息里的工作状态、报警、日志（研判时段前后放宽一小时）。 */
    private List<AnomalyRules.Info> siteInfo(List<Long> dauIds, Instant begin, Instant end) {
        if (dauIds.isEmpty()) {
            return List.of();
        }
        SqlConditions c = new SqlConditions().in("dau_id", dauIds).in("info_id", List.of("i12001", "i12002", "i11001"))
                .raw("data_time >= ?", DbTimes.toDb(begin.minus(Duration.ofHours(1))))
                .raw("data_time <= ?", DbTimes.toDb(end));
        return jdbc.query("select data_time, pol_id, info_id, info_value from eh_site_info" + c.where()
                + " order by data_time limit 500", (rs, n) -> new AnomalyRules.Info(DbTimes.get(rs, "data_time"),
                rs.getString("pol_id"), rs.getString("info_id"), rs.getString("info_value")), c.args());
    }

    /** 监测设备台账里这个因子的量程。 */
    private Double range(List<Long> dauIds, String code, boolean upper) {
        if (dauIds.isEmpty()) {
            return null;
        }
        SqlConditions c = new SqlConditions().in("dau_id", dauIds).eq("factor_code", code);
        List<BigDecimal> v = jdbc.queryForList("select " + (upper ? "range_upper" : "range_lower") + " from eh_instrument"
                + c.where() + " limit 1", BigDecimal.class, c.args());
        return v.isEmpty() || v.getFirst() == null ? null : v.getFirst().doubleValue();
    }
}
