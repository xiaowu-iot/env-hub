package io.github.xiaowuiot.env.ai.agent;

import io.github.xiaowuiot.env.ai.model.ToolCall;

/**
 * 执行模型发起的工具调用。Agent 循环只依赖这个接口，测试里可以换成假的。
 */
@FunctionalInterface
public interface ToolExecutor {

    Invocation execute(ToolCall call, ToolContext ctx);
}
