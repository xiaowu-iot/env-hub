package io.github.xiaowuiot.env.ai.model;

import tools.jackson.databind.JsonNode;

/**
 * 模型要求调用的工具。
 *
 * @param arguments  解析后的参数（对象）；解析失败时是空对象
 * @param parseError 参数不是合法 JSON 时的原因，正常为空。这种调用不执行，原样告诉模型让它重试
 */
public record ToolCall(String id, String name, JsonNode arguments, String parseError) {

    public boolean valid() {
        return parseError == null;
    }
}
