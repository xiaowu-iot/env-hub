package io.github.xiaowuiot.env.ai.agent;

import tools.jackson.databind.JsonNode;

import java.util.Objects;

/**
 * 工具执行结果。封闭层次，调用方用 switch 处理，不会漏掉「待确认」这种情况。
 */
public sealed interface ToolResult {

    /**
     * 查询得到的数据。
     *
     * @param value   交给模型的数据（会序列化成 JSON，过长截断）
     * @param summary 一句话摘要，推给前端展示「思考过程」、写日志
     */
    record Data(Object value, String summary) implements ToolResult {
    }

    /**
     * 写操作不直接执行，生成待确认动作。
     *
     * @param title   一句话说明要做什么（「给 某某站的数采仪下发：提取实时数据」）
     * @param detail  补充说明，可以为空
     * @param payload 确认后执行所需的全部参数，存库；确认时交回 {@link ConfirmableTool#perform}
     */
    record Proposal(String title, String detail, JsonNode payload) implements ToolResult {
        public Proposal {
            Objects.requireNonNull(title, "title");
            Objects.requireNonNull(payload, "payload");
        }
    }

    record Error(String message) implements ToolResult {
    }

    static Data data(Object value, String summary) {
        return new Data(value, summary);
    }

    static Error error(String message) {
        return new Error(message);
    }
}
