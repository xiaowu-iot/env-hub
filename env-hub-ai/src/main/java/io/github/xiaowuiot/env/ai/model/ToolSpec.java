package io.github.xiaowuiot.env.ai.model;

import tools.jackson.databind.JsonNode;

/**
 * 交给模型的工具定义。
 *
 * @param inputSchema JSON Schema（type=object）
 */
public record ToolSpec(String name, String description, JsonNode inputSchema) {
}
