package io.github.xiaowuiot.env.ai.agent;

import io.github.xiaowuiot.env.ai.agent.action.ActionView;

/**
 * 一次工具调用的结果（框架层面）。
 *
 * @param modelText 交给模型的文字（数据的 JSON、待确认说明或错误）
 * @param summary   给人看的一句话
 * @param data      数据结果的原始对象（MCP 用来输出结构化内容），非数据结果为空
 * @param action    生成的待确认动作，没有为空
 */
public record Invocation(String tool, Outcome outcome, String modelText, String summary, Object data, ActionView action,
                         long durationMs) {

    public enum Outcome {DATA, ACTION, ERROR}

    public boolean error() {
        return outcome == Outcome.ERROR;
    }
}
