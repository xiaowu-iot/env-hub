package io.github.xiaowuiot.env.ai.tool;

import io.github.xiaowuiot.env.ai.agent.AgentTool;
import io.github.xiaowuiot.env.ai.agent.Schemas;
import io.github.xiaowuiot.env.ai.agent.ToolContext;
import io.github.xiaowuiot.env.ai.agent.ToolResult;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.alarm.AlarmService;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

/**
 * 查报警：按状态、类型、站点、时间段，新的在前。
 */
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class QueryAlarmsTool implements AgentTool {

    private static final JsonNode SCHEMA = Schemas.object()
            .enumeration("status", "状态：OPEN 未处理、ACKED 已确认、CLOSED 已关闭；不填为全部", "OPEN", "ACKED", "CLOSED")
            .enumeration("type", "类型：OVER_LIMIT 超标、OFFLINE 离线、FLAG_ABNORMAL 标记异常、CONSTANT 恒值、JUMP 突变、"
                            + "KEY_EXPIRING 密钥将到期、FORWARD_DOWN 转发中断、MISSING 缺数",
                    "OVER_LIMIT", "OFFLINE", "FLAG_ABNORMAL", "CONSTANT", "JUMP", "KEY_EXPIRING", "FORWARD_DOWN", "MISSING")
            .id("siteId", "站点 ID")
            .string("begin", "按产生时间的开始，ISO-8601 带时区", 40)
            .string("end", "按产生时间的结束", 40)
            .integer("limit", "最多返回几条，默认 20", 1, 50)
            .build();

    private final AlarmService alarms;
    private final ZoneId zone;

    public record Alarm(long id, String type, String typeName, int level, String status, Long siteId, String siteName,
                        String mn, String factorCode, String factorName, String value, String limitValue,
                        Instant firstAt, Instant lastAt, int count, Instant recoveredAt, String detail) {
    }

    public record Result(long total, int returned, List<Alarm> alarms) {
    }

    @Override
    public String name() {
        return "query_alarms";
    }

    @Override
    public String description() {
        return Messages.get("ai.tool.query_alarms.description");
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
        return "alarm:view";
    }

    @Override
    public ToolResult invoke(JsonNode args, ToolContext ctx) {
        int limit = ToolArgs.limit(args, 20, 50);
        PageResult<AlarmService.AlarmView> page = alarms.page(ToolArgs.upper(args, "status"), ToolArgs.upper(args, "type"),
                null, ToolArgs.number(args, "siteId"), null, ToolArgs.time(args, "begin", zone),
                ToolArgs.time(args, "end", zone), PageQuery.of(1, limit));
        List<Alarm> list = page.items().stream().map(a -> new Alarm(a.id(), a.type(), a.typeName(), a.level(), a.status(),
                a.siteId(), a.siteName(), a.mn(), a.factorCode(), a.factorName(), a.value(), a.limitValue(), a.firstAt(),
                a.lastAt(), a.count(), a.recoveredAt(), a.detail())).toList();
        return ToolResult.data(new Result(page.total(), list.size(), list),
                Messages.get("ai.tool.query_alarms.summary", page.total(), list.size()));
    }
}
