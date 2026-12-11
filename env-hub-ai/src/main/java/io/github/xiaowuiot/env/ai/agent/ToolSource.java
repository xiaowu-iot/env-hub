package io.github.xiaowuiot.env.ai.agent;

/**
 * 工具调用从哪来。
 */
public enum ToolSource {
    /** 平台助手对话 */
    AGENT,
    /** 外部 Agent 经 MCP 调用 */
    MCP,
    /** 运维值守巡检 */
    PATROL,
    /** AI 辅助功能（推送配置助手、809 查岗起草） */
    ASSIST
}
