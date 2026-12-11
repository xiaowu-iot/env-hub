package io.github.xiaowuiot.env.ai;

import io.github.xiaowuiot.env.core.common.ErrorCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.experimental.Accessors;

/**
 * AI 与 Agent 错误码（50xxx）：500xx 开关与模型，501xx 待确认动作，502xx 工具，504xx MCP，505xx 会话。
 * 503xx 留给 AI 辅助功能。
 */
@Getter
@Accessors(fluent = true)
@RequiredArgsConstructor
public enum AiError implements ErrorCode {

    DISABLED(50001, "AI 功能未启用", 503),
    MODEL_NOT_CONFIGURED(50002, "还没有配置可用的模型", 503),
    MODEL_CALL_FAILED(50003, "模型调用失败", 502),
    MODEL_TIMEOUT(50004, "模型响应超时", 504),
    MODEL_BUSY(50005, "模型繁忙，请稍后再试", 429),
    MODEL_REFUSED(50006, "模型拒绝回答这个问题", 422),
    MODEL_OUTPUT_INVALID(50007, "模型输出格式不正确", 502),

    ACTION_NOT_FOUND(50101, "待确认动作不存在", 404),
    ACTION_STATE(50102, "动作已处理，不能重复操作", 409),
    ACTION_EXPIRED(50103, "动作已过期，请重新发起", 410),
    ACTION_FORBIDDEN(50104, "没有权限处理这个动作", 403),

    TOOL_NOT_FOUND(50201, "工具不存在", 404),
    TOOL_ARGUMENTS_INVALID(50202, "工具参数不正确", 400),
    TOOL_NOT_ALLOWED(50203, "当前身份不能使用这个工具", 403),

    MCP_DISABLED(50401, "MCP Server 未启用", 503),
    MCP_KEY_INVALID(50402, "MCP 访问密钥无效或已过期", 401),

    CONVERSATION_NOT_FOUND(50501, "会话不存在", 404),
    CONVERSATION_BUSY(50502, "这个会话还有一轮回答没结束", 409);

    private final int code;
    private final String message;
    private final int httpStatus;
}
