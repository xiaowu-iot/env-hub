package io.github.xiaowuiot.env.ai.model;

/**
 * 按用途选好模型档案后调用：Agent 循环只依赖这个，不关心档案、日志、并发控制。
 */
@FunctionalInterface
public interface ChatCaller {

    ChatResponse call(ChatRequest request, StreamListener listener);
}
