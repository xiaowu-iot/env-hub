package io.github.xiaowuiot.env.ai.tool;

import io.github.xiaowuiot.env.ai.agent.AgentTool;
import io.github.xiaowuiot.env.ai.agent.Schemas;
import io.github.xiaowuiot.env.ai.agent.ToolContext;
import io.github.xiaowuiot.env.ai.agent.ToolResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.data.DataQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 查历史数据：一个站点一个因子一段时间的曲线。统计数（点数、最小、最大、平均、超限点数）由平台算好；
 * 数据点太多时均匀抽样到 {@value #MAX_POINTS} 个，并在结果里说明。
 */
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class QueryHistoryTool implements AgentTool {

    static final int MAX_POINTS = 60;

    private static final JsonNode SCHEMA = Schemas.object()
            .id("siteId", "站点 ID")
            .string("factorCode", "因子编码，如 w01018（COD）、a34013（颗粒物）；不确定时先用 site_latest 看这个站点有哪些因子", 16)
            .enumeration("period", "数据周期：RTD 实时、MINUTE 分钟、HOUR 小时、DAY 日；默认 HOUR", "RTD", "MINUTE", "HOUR", "DAY")
            .string("begin", "开始时间，ISO-8601 带时区（如 2026-12-10T00:00:00+08:00）；默认结束时间往前 24 小时", 40)
            .string("end", "结束时间，默认现在", 40)
            .require("siteId", "factorCode")
            .build();

    private final DataQueryService query;
    private final ZoneId zone;
    private final Clock clock;

    public record Point(Instant t, BigDecimal v, String flag) {
    }

    /**
     * @param count          时间段内的点数（降采样前由数据服务给出的点数）
     * @param overLimitCount 超过上限或低于下限的点数（只比较值，不看标记）
     * @param sampled        点数超过上限时均匀抽样了，points 不是全部
     * @param downsampled    数据服务已经按时间桶降采样（点数太多时）
     */
    public record Result(long siteId, String factorCode, String name, String unit, String period, Instant begin,
                         Instant end, int count, BigDecimal min, BigDecimal max, BigDecimal avg, int overLimitCount,
                         BigDecimal upperLimit, BigDecimal lowerLimit, Instant firstAt, Instant lastAt,
                         boolean downsampled, boolean sampled, List<Point> points) {
    }

    @Override
    public String name() {
        return "query_history";
    }

    @Override
    public String description() {
        return Messages.get("ai.tool.query_history.description");
    }

    @Override
    public JsonNode inputSchema() {
        return SCHEMA;
    }

    @Override
    public boolean readOnly() {
        return true;
    }

    @Override
    public String permission() {
        return "data:view";
    }

    @Override
    public ToolResult invoke(JsonNode args, ToolContext ctx) {
        long siteId = ToolArgs.number(args, "siteId");
        String factor = ToolArgs.text(args, "factorCode");
        String period = Objects.requireNonNullElse(ToolArgs.upper(args, "period"), "HOUR");
        Instant end = Objects.requireNonNullElse(ToolArgs.time(args, "end", zone), clock.instant());
        Instant begin = Objects.requireNonNullElse(ToolArgs.time(args, "begin", zone), end.minus(Duration.ofHours(24)));
        DataQueryService.Series s = query.series(siteId, factor, period, begin, end, false);
        List<DataQueryService.SeriesPoint> pts = s.points().stream().filter(p -> p.v() != null).toList();
        BigDecimal min = null;
        BigDecimal max = null;
        BigDecimal sum = BigDecimal.ZERO;
        int over = 0;
        for (DataQueryService.SeriesPoint p : pts) {
            min = min == null || p.v().compareTo(min) < 0 ? p.v() : min;
            max = max == null || p.v().compareTo(max) > 0 ? p.v() : max;
            sum = sum.add(p.v());
            if (s.upperLimit() != null && p.v().compareTo(s.upperLimit()) > 0
                    || s.lowerLimit() != null && p.v().compareTo(s.lowerLimit()) < 0) {
                over++;
            }
        }
        BigDecimal avg = pts.isEmpty() ? null : sum.divide(BigDecimal.valueOf(pts.size()), 4, RoundingMode.HALF_UP)
                .stripTrailingZeros();
        List<Point> sample = sample(pts);
        Result r = new Result(siteId, s.factorCode(), s.name(), s.unit(), period, begin, end, pts.size(), min, max, avg,
                over, s.upperLimit(), s.lowerLimit(), pts.isEmpty() ? null : pts.getFirst().t(),
                pts.isEmpty() ? null : pts.getLast().t(), s.downsampled(), sample.size() < pts.size(), sample);
        return ToolResult.data(r, Messages.get("ai.tool.query_history.summary", s.name() == null ? factor : s.name(),
                pts.size()));
    }

    /** 均匀抽样，首尾一定保留。 */
    static List<Point> sample(List<DataQueryService.SeriesPoint> pts) {
        List<Point> out = new ArrayList<>();
        if (pts.size() <= MAX_POINTS) {
            pts.forEach(p -> out.add(new Point(p.t(), p.v(), p.flag())));
            return out;
        }
        double step = (pts.size() - 1) / (double) (MAX_POINTS - 1);
        for (int i = 0; i < MAX_POINTS; i++) {
            DataQueryService.SeriesPoint p = pts.get((int) Math.round(i * step));
            out.add(new Point(p.t(), p.v(), p.flag()));
        }
        return out;
    }
}
