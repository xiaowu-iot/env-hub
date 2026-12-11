package io.github.xiaowuiot.env.ai.model;

/**
 * 模型接口客户端：把一次 {@link ChatRequest} 按档案的协议发出去。默认实现 {@link HttpChatClient}；
 * 测试里换成假的，不连真实接口。
 */
public interface ChatClient {

    /**
     * @param listener 不为空时走流式（SSE），文字增量通过它回调；为空时一次性返回
     * @throws ModelCallException 调用失败（已按配置重试过）
     */
    ChatResponse chat(ModelProfile profile, ChatRequest request, StreamListener listener);
}
