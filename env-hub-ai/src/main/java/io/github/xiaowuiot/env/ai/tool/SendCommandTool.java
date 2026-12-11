package io.github.xiaowuiot.env.ai.tool;

import io.github.xiaowuiot.env.ai.agent.ActionOutcome;
import io.github.xiaowuiot.env.ai.agent.ConfirmableTool;
import io.github.xiaowuiot.env.ai.agent.Schemas;
import io.github.xiaowuiot.env.ai.agent.ToolContext;
import io.github.xiaowuiot.env.ai.agent.ToolResult;
import io.github.xiaowuiot.env.core.command.CommandGateway;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.command.CommandCenterService;
import io.github.xiaowuiot.env.platform.ledger.DauService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 下发命令（写工具）：先按这台数采仪的命令目录核对（版本支持、参数在目录里、必填齐全），生成待确认动作；
 * 用户确认后按确认人的身份走命令中心下发，命令中心会再按目录完整校验一遍。
 * 赋码、换钥、改访问密码要同步台账，走专门流程，这里不开放。
 */
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class SendCommandTool implements ConfirmableTool {

    private static final JsonNode SCHEMA = Schemas.object()
            .id("dauId", "数采仪 ID")
            .string("mn", "数采仪 MN（不知道 ID 时用）", 32)
            .string("cn", "命令编码（4 位），如 2011 提取实时数据、1011 提取现场机时间、3020 提取现场机信息", 4)
            .object("params", "命令参数：字段名 → 值，时间用 ISO-8601 带时区；没有参数的命令不填", Schemas.anyObject())
            .require("cn")
            .build();

    private final DauService daus;
    private final CommandCenterService center;

    @Override
    public String name() {
        return "send_command";
    }

    @Override
    public String description() {
        return Messages.get("ai.tool.send_command.description");
    }

    @Override
    public JsonNode inputSchema() {
        return SCHEMA;
    }

    @Override
    public String permission() {
        return "command:send";
    }

    @Override
    public ToolResult invoke(JsonNode args, ToolContext ctx) {
        DauService.DauView d = ToolArgs.dau(daus, args);
        String cn = ToolArgs.text(args, "cn");
        CommandCenterService.CatalogView catalog = center.catalog(d.id());
        CommandCenterService.CommandItem item = catalog.commands().stream().filter(c -> c.cn().equals(cn)).findFirst()
                .orElse(null);
        if (item == null) {
            return ToolResult.error(Messages.get("ai.tool.send_command.unknown", cn));
        }
        if (item.dedicated()) {
            return ToolResult.error(Messages.get("ai.tool.send_command.dedicated", item.name(), cn,
                    item.dedicatedHint() == null ? "" : item.dedicatedHint()));
        }
        if (!item.available()) {
            return ToolResult.error(Messages.get("ai.tool.send_command.unavailable", item.name(), cn,
                    item.unavailableReason() == null ? "" : item.unavailableReason()));
        }
        JsonNode params = args.path("params");
        Map<String, CommandCenterService.FieldView> fields = item.fields().stream()
                .collect(Collectors.toMap(CommandCenterService.FieldView::key, f -> f, (a, b) -> a, LinkedHashMap::new));
        ObjectNode clean = JsonNodeFactory.instance.objectNode();
        if (params.isObject()) {
            for (Map.Entry<String, JsonNode> e : params.properties()) {
                if (!fields.containsKey(e.getKey())) {
                    return ToolResult.error(Messages.get("ai.tool.send_command.extraParam", e.getKey(), fields.keySet()));
                }
                clean.set(e.getKey(), e.getValue());
            }
        }
        for (CommandCenterService.FieldView f : fields.values()) {
            if (f.required() && f.defaultValue() == null && !clean.hasNonNull(f.key())) {
                return ToolResult.error(Messages.get("ai.tool.send_command.missingParam", f.key(), f.label()));
            }
        }
        ObjectNode payload = JsonNodeFactory.instance.objectNode().put("dauId", d.id()).put("mn", d.mn()).put("cn", cn);
        payload.set("params", clean);
        String target = d.siteName() == null ? d.mn() : d.siteName() + " / " + d.mn();
        String detail = clean.isEmpty() ? null : Messages.get("ai.tool.send_command.detail", clean.toString());
        if (!catalog.online()) {
            detail = (detail == null ? "" : detail + " ") + Messages.get("ai.tool.send_command.offlineNote");
        }
        return new ToolResult.Proposal(Messages.get("ai.tool.send_command.title", target, item.name(), cn), detail, payload);
    }

    @Override
    public Set<String> editableFields() {
        return Set.of("params");
    }

    @Override
    public ActionOutcome perform(JsonNode payload, ToolContext ctx) {
        Map<String, Object> params = new LinkedHashMap<>();
        JsonNode p = payload.path("params");
        if (p.isObject()) {
            for (Map.Entry<String, JsonNode> e : p.properties()) {
                JsonNode v = e.getValue();
                params.put(e.getKey(), v.isNumber() ? v.numberValue() : v.isBoolean() ? v.booleanValue()
                        : v.isString() ? v.stringValue() : v.toString());
            }
        }
        DauService.CommandRef ref = center.send(new CommandCenterService.SendForm(payload.path("dauId").asLong(),
                payload.path("cn").asString(""), params, null), CommandGateway.Source.AI);
        return ActionOutcome.ok(Messages.get("ai.tool.send_command.sent", String.valueOf(ref.commandId())),
                Map.of("commandId", ref.commandId()));
    }
}
