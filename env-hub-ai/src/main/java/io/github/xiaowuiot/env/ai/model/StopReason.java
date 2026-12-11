package io.github.xiaowuiot.env.ai.model;

/**
 * 模型停下来的原因（两种协议归一）。
 */
public enum StopReason {
    /** 正常回答完 */
    END,
    /** 要调用工具 */
    TOOL_CALLS,
    /** 达到 max_tokens，回答（或工具参数）被截断 */
    MAX_TOKENS,
    /** 模型拒绝回答 / 内容被过滤 */
    REFUSAL,
    OTHER
}
