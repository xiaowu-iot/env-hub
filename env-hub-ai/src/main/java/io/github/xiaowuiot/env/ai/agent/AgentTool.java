package io.github.xiaowuiot.env.ai.agent;

import tools.jackson.databind.JsonNode;

/**
 * Agent 工具。实现成 Spring Bean 就会被 {@link ToolRegistry} 自动登记，平台助手和 MCP Server 都能用。
 * <p>
 * 约定：
 * <ul>
 *   <li>工具在调用者的身份下执行：权限点由框架先查，数据权限由工具里调用的平台服务（带 AccessGuard）负责</li>
 *   <li>只读工具直接返回数据；会改变状态的工具实现 {@link ConfirmableTool}，{@link #invoke} 只生成待确认动作</li>
 *   <li>数字由平台算好再交给模型，不要让模型自己数、自己算</li>
 * </ul>
 */
public interface AgentTool {

    /** 小写字母、数字、下划线，模型和 MCP 客户端靠它调用。 */
    String name();

    /** 给模型看的说明：什么时候用、返回什么。 */
    String description();

    /** 参数的 JSON Schema（type=object）。 */
    JsonNode inputSchema();

    boolean readOnly();

    /** 需要的权限点，如 {@code monitor:view}。 */
    String permission();

    /** 依赖的模块没启用（比如本节点没有互联角色）时返回 false，工具不出现在列表里。 */
    default boolean available() {
        return true;
    }

    /**
     * @param args 已按 schema 校验过的参数
     */
    ToolResult invoke(JsonNode args, ToolContext ctx);
}
