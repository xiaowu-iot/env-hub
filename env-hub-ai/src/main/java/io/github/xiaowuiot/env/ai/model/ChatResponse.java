package io.github.xiaowuiot.env.ai.model;

import java.util.List;

/**
 * 模型的一次回答（两种协议归一）。
 *
 * @param model 接口实际返回的模型名
 */
public record ChatResponse(String text, List<ToolCall> toolCalls, StopReason stopReason, TokenUsage usage,
                           String model, NativeContent nativeContent) {

    public ChatResponse {
        text = text == null ? "" : text;
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
        usage = usage == null ? TokenUsage.ZERO : usage;
    }

    public boolean hasToolCalls() {
        return !toolCalls.isEmpty();
    }

    public ChatMessage.Assistant toMessage() {
        return new ChatMessage.Assistant(text, toolCalls, nativeContent);
    }
}
