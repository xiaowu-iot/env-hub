package io.github.xiaowuiot.env.ai.agent;

import io.github.xiaowuiot.env.ai.agent.action.ActionView;
import tools.jackson.databind.JsonNode;

/**
 * 对话过程中推给前端的事件（SSE 的 event 名见 {@link #name()}），让用户看到调了什么工具、得到什么、最终回答。
 * 顺序：start → (text | tool_call → tool_result [→ confirm])* → [error] → done。
 */
public sealed interface AgentEvent {

    String name();

    /** 会话已建立（新会话从这里拿到 ID）。 */
    record Started(long conversationId, String title) implements AgentEvent {
        public String name() {
            return "start";
        }
    }

    /** 模型输出的文字增量。 */
    record TextDelta(int step, String text) implements AgentEvent {
        public String name() {
            return "text";
        }
    }

    /**
     * @param arguments 模型给的参数（已打码）
     */
    record ToolStarted(int step, String callId, String tool, JsonNode arguments) implements AgentEvent {
        public String name() {
            return "tool_call";
        }
    }

    /**
     * @param outcome DATA 查到数据 / ACTION 生成了待确认动作 / ERROR 出错
     * @param summary 一句话结果
     */
    record ToolFinished(int step, String callId, String tool, String outcome, String summary, Long actionId,
                        long durationMs) implements AgentEvent {
        public String name() {
            return "tool_result";
        }
    }

    /** 写工具生成了待确认动作：前端显示确认卡片（确认 / 拒绝调 /api/v1/ai/actions/{id}/confirm|reject）。 */
    record Confirm(int step, String callId, String tool, ActionView action) implements AgentEvent {
        public String name() {
            return "confirm";
        }
    }

    record Failed(int code, String message) implements AgentEvent {
        public String name() {
            return "error";
        }
    }

    /**
     * 一轮结束，总是最后一个事件。
     *
     * @param stop 结束原因，见 {@link AgentOutcome.Stop}
     * @param text 最终回答全文
     */
    record Done(long conversationId, String stop, String text, int steps, int inputTokens, int outputTokens)
            implements AgentEvent {
        public String name() {
            return "done";
        }
    }
}
