package io.github.xiaowuiot.env.ai.model;

import io.github.xiaowuiot.env.core.i18n.Messages;
import java.util.List;
import java.util.Objects;

/**
 * 一次模型调用。
 *
 * @param system     系统提示词；同一会话内保持不变，Claude 才能复用缓存、校验思考块
 * @param tools      可用工具，没有传空列表
 * @param jsonOutput 要求只输出一个 JSON 对象（OpenAI 兼容接口用 response_format，Claude 靠提示词）
 * @param maxTokens  覆盖档案里的最大 token，空表示用档案的
 */
public record ChatRequest(CallPurpose purpose, String system, List<ChatMessage> messages, List<ToolSpec> tools,
                          boolean jsonOutput, Integer maxTokens) {

    public ChatRequest {
        Objects.requireNonNull(purpose, "purpose");
        messages = List.copyOf(messages);
        tools = tools == null ? List.of() : List.copyOf(tools);
    }

    /** 最常见的形式：系统提示 + 一条用户消息，不带工具。 */
    public static ChatRequest simple(CallPurpose purpose, String system, String user, boolean json) {
        return new ChatRequest(purpose, Prompts.withLanguage(system), List.of(ChatMessage.User.text(user)), List.of(), json, null);
    }
}
