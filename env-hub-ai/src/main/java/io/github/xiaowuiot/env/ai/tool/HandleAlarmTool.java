package io.github.xiaowuiot.env.ai.tool;

import io.github.xiaowuiot.env.ai.agent.ActionOutcome;
import io.github.xiaowuiot.env.ai.agent.ConfirmableTool;
import io.github.xiaowuiot.env.ai.agent.Schemas;
import io.github.xiaowuiot.env.ai.agent.ToolContext;
import io.github.xiaowuiot.env.ai.agent.ToolResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.alarm.AlarmService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.Map;
import java.util.Set;

/**
 * 确认 / 关闭报警（写工具）：生成待确认动作，用户确认后按确认人的身份处理，处置人记确认人。
 */
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class HandleAlarmTool implements ConfirmableTool {

    static final String ACK = "ACK";
    static final String CLOSE = "CLOSE";

    private static final JsonNode SCHEMA = Schemas.object()
            .id("alarmId", "报警 ID（用 query_alarms 查）")
            .enumeration("action", "ACK 确认（只能确认未处理的）、CLOSE 关闭（未处理、已确认的都能关）", ACK, CLOSE)
            .string("remark", "处置备注", 255)
            .require("alarmId", "action")
            .build();

    private final AlarmService alarms;

    @Override
    public String name() {
        return "handle_alarm";
    }

    @Override
    public String description() {
        return Messages.get("ai.tool.handle_alarm.description");
    }

    @Override
    public JsonNode inputSchema() {
        return SCHEMA;
    }

    @Override
    public String permission() {
        return "alarm:handle";
    }

    @Override
    public ToolResult invoke(JsonNode args, ToolContext ctx) {
        long id = ToolArgs.number(args, "alarmId");
        String action = ToolArgs.upper(args, "action");
        AlarmService.AlarmView a = alarms.get(id);
        if (ACK.equals(action) && !"OPEN".equals(a.status())) {
            return ToolResult.error(Messages.get("ai.tool.handle_alarm.notOpen", a.status()));
        }
        if (CLOSE.equals(action) && "CLOSED".equals(a.status())) {
            return ToolResult.error(Messages.get("ai.tool.handle_alarm.closed"));
        }
        ObjectNode payload = JsonNodeFactory.instance.objectNode().put("alarmId", id).put("action", action);
        String remark = ToolArgs.text(args, "remark");
        payload.put("remark", remark);
        String what = String.join(" ", nz(a.siteName()), nz(a.typeName()), nz(a.factorName())).strip();
        return new ToolResult.Proposal(Messages.get("ai.tool.handle_alarm.title." + action, what, String.valueOf(id)),
                remark == null ? null : Messages.get("ai.tool.handle_alarm.remark", remark), payload);
    }

    @Override
    public Set<String> editableFields() {
        return Set.of("remark");
    }

    @Override
    public ActionOutcome perform(JsonNode payload, ToolContext ctx) {
        long id = payload.path("alarmId").asLong();
        String action = payload.path("action").asString("");
        JsonNode r = payload.get("remark");
        String remark = r == null || r.isNull() ? null : r.asString();
        if (CLOSE.equals(action)) {
            alarms.close(id, remark);
        } else {
            alarms.ack(id, remark);
        }
        return ActionOutcome.ok(Messages.get("ai.tool.handle_alarm.done." + (CLOSE.equals(action) ? CLOSE : ACK),
                String.valueOf(id)), Map.of("alarmId", id));
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
