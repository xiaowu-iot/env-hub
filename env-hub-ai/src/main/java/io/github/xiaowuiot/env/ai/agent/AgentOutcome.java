package io.github.xiaowuiot.env.ai.agent;

import io.github.xiaowuiot.env.ai.model.ChatMessage;
import io.github.xiaowuiot.env.ai.model.TokenUsage;

import java.util.List;
import java.util.Map;

/**
 * 一轮 Agent 运行的结果。
 *
 * @param produced  本轮新产生的消息（助手消息、工具结果），按顺序存库，下一轮作为历史
 * @param actionIds 本轮生成的待确认动作：工具调用 ID → 动作 ID，存库时挂到对应的工具结果上，打开历史会话能还原确认卡片
 * @param errorCode 失败时的错误码（stop=FAILED）
 */
public record AgentOutcome(Stop stop, String text, int steps, TokenUsage usage, List<ChatMessage> produced,
                           Map<String, Long> actionIds, int errorCode, String errorMessage) {

    public enum Stop {
        /** 模型给出了最终回答 */
        FINISHED,
        /** 达到最大步数 */
        STEP_LIMIT,
        /** 超出 token 预算 */
        TOKEN_BUDGET,
        /** 超时 */
        TIMEOUT,
        /** 回答被 max_tokens 截断 */
        TRUNCATED,
        /** 模型拒绝回答 */
        REFUSED,
        /** 调用模型出错 */
        FAILED
    }

    public AgentOutcome {
        produced = List.copyOf(produced);
        actionIds = Map.copyOf(actionIds);
    }
}
