package io.github.xiaowuiot.env.ai.model;

import io.github.xiaowuiot.env.core.i18n.Messages;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 协议转换里共用的小工具。
 */
final class Json {

    private Json() {
    }

    /** 节点的文字：缺失 / null 为空串，字符串取值，其他类型取 JSON 文本。 */
    static String text(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return "";
        }
        return node.isString() ? node.stringValue() : node.toString();
    }

    /** 模型给出的工具参数（JSON 文本）→ 工具调用；不是合法 JSON 对象时记下原因，不执行。 */
    static ToolCall toolCall(JsonMapper json, String id, String name, String raw) {
        if (raw == null || raw.isBlank()) {
            return new ToolCall(id, name, json.createObjectNode(), null);
        }
        try {
            JsonNode node = json.readTree(raw);
            if (node != null && node.isObject()) {
                return new ToolCall(id, name, node, null);
            }
            return new ToolCall(id, name, json.createObjectNode(), Messages.get("ai.json.notObject"));
        } catch (JacksonException e) {
            return new ToolCall(id, name, json.createObjectNode(), Messages.get("ai.json.invalid", abbreviate(raw, 200)));
        }
    }

    static String abbreviate(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
