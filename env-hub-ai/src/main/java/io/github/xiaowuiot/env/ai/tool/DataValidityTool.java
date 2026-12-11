package io.github.xiaowuiot.env.ai.tool;

import io.github.xiaowuiot.env.ai.agent.AgentTool;
import io.github.xiaowuiot.env.ai.agent.Schemas;
import io.github.xiaowuiot.env.ai.agent.ToolContext;
import io.github.xiaowuiot.env.ai.agent.ToolResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.validity.ValidityService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.time.Clock;
import java.time.YearMonth;
import java.time.ZoneId;

/**
 * 数据完整性：一个站点一个月的传输率、有效率、传输有效率、日数据有效率，以及各因子明细（比例 0~100）。
 */
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class DataValidityTool implements AgentTool {

    private static final JsonNode SCHEMA = Schemas.object()
            .id("siteId", "站点 ID")
            .string("month", "月份 YYYY-MM，默认本月", 7)
            .require("siteId")
            .build();

    private final ValidityService validity;
    private final ZoneId zone;
    private final Clock clock;

    @Override
    public String name() {
        return "data_validity";
    }

    @Override
    public String description() {
        return Messages.get("ai.tool.data_validity.description");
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
        return "validity:view";
    }

    @Override
    public ToolResult invoke(JsonNode args, ToolContext ctx) {
        String month = ToolArgs.text(args, "month");
        if (month == null) {
            month = YearMonth.from(clock.instant().atZone(zone)).toString();
        }
        ValidityService.RateView rate = validity.rate(ToolArgs.number(args, "siteId"), month);
        return ToolResult.data(rate, Messages.get("ai.tool.data_validity.summary", month,
                rate.transmissionValidRate() == null ? "-" : rate.transmissionValidRate().toPlainString()));
    }
}
