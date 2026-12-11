package io.github.xiaowuiot.env.ai.model;

/**
 * 流式输出的回调，在读取响应的线程里调用，实现方不要阻塞太久。
 */
@FunctionalInterface
public interface StreamListener {

    void onTextDelta(String delta);
}
