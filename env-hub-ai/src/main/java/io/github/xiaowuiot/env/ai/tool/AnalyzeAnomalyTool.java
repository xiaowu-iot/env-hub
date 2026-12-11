package io.github.xiaowuiot.env.ai.tool;

import io.github.xiaowuiot.env.ai.agent.AgentTool;
import io.github.xiaowuiot.env.ai.agent.Schemas;
import io.github.xiaowuiot.env.ai.agent.ToolContext;
import io.github.xiaowuiot.env.ai.agent.ToolResult;
import io.github.xiaowuiot.env.ai.assist.anomaly.AnomalyService;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.i18n.Messages;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Objects;

/**
 * 数据异常研判：某站点某因子一段时间的数据，判断更像仪器问题还是真实排放变化（恒值、突变、标记、和同站其他因子对照）。
 */
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class AnalyzeAnomalyTool implements AgentTool {

    private static final JsonNode SCHEMA = Schemas.object()
            .id("siteId", "站点 ID")
            .string("factorCode", "因子编码，如 w01018（COD）；不确定时先用 site_latest 看这个站点有哪些因子", 16)
            .string("begin", "开始时间，ISO-8601 带时区；默认结束时间往前 24 小时", 40)
            .string("end", "结束时间，默认现在", 40)
            .enumeration("period", "数据周期，不填按时间跨度自动选", "MINUTE", "HOUR", "DAY")
            .require("siteId", "factorCode")
            .build();

    private final AnomalyService anomaly;
    private final ZoneId zone;
    private final Clock clock;

    @Override
    public String name() {
        return "analyze_anomaly";
    }

    @Override
    public String description() {
        return Messages.get("ai.tool.analyze_anomaly.description");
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
        Instant end = Objects.requireNonNullElse(ToolArgs.time(args, "end", zone), clock.instant());
        Instant begin = Objects.requireNonNullElse(ToolArgs.time(args, "begin", zone), end.minus(Duration.ofHours(24)));
        AnomalyService.Result r = anomaly.analyze(new AnomalyService.Request(ToolArgs.number(args, "siteId"),
                ToolArgs.text(args, "factorCode"), begin, end, ToolArgs.upper(args, "period")));
        return ToolResult.data(r, Messages.get("ai.tool.analyze_anomaly.summary", r.factorName(), r.tendency()));
    }
}
