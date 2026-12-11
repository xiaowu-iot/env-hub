package io.github.xiaowuiot.env.ai.model;

import java.util.List;

/**
 * 与协议无关的对话消息。系统提示词不在这里，放在 {@link ChatRequest#system()}。
 */
public sealed interface ChatMessage {

    record User(List<ContentPart> parts) implements ChatMessage {
        public User {
            parts = List.copyOf(parts);
        }

        public static User text(String text) {
            return new User(List.of(new ContentPart.Text(text)));
        }
    }

    /**
     * @param nativeContent 模型原样返回的内容，没有为空
     */
    record Assistant(String text, List<ToolCall> toolCalls, NativeContent nativeContent) implements ChatMessage {
        public Assistant {
            text = text == null ? "" : text;
            toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
        }

        public static Assistant text(String text) {
            return new Assistant(text, List.of(), null);
        }
    }

    /**
     * 工具执行结果，紧跟在发起调用的助手消息之后。
     */
    record ToolResult(String callId, String name, String content, boolean error) implements ChatMessage {
    }
}
