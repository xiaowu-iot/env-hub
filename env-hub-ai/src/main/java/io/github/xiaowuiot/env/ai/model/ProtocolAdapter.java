package io.github.xiaowuiot.env.ai.model;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.util.Map;

/**
 * 一种模型协议的报文转换：请求体怎么拼、响应怎么解析、流式事件怎么累积。纯函数，不做 IO，
 * 所以两种协议的格式都可以用录好的报文单测。加一种协议 = 加一个实现进 permits。
 */
public sealed interface ProtocolAdapter permits OpenAiAdapter, AnthropicAdapter {

    ChatProtocol protocol();

    URI endpoint(ModelProfile profile);

    /** 除 Content-Type 以外的请求头（认证、版本）。 */
    Map<String, String> headers(ModelProfile profile);

    ObjectNode requestBody(ModelProfile profile, ChatRequest request, boolean stream);

    ChatResponse parseResponse(JsonNode body);

    StreamAccumulator newStream(StreamListener listener);

    /** 从错误响应体里取出对端的错误说明（不同协议结构不同），取不到返回原文的开头。 */
    String errorMessage(String body);

    /**
     * 累积一次流式响应。
     */
    interface StreamAccumulator {

        /**
         * @throws ModelCallException 对端在流里发来错误
         */
        void onEvent(SseParser.SseEvent event);

        /** 收到了结束标志（不是所有接口都发，可以为 false）。 */
        boolean completed();

        /** 已经往外推过文字了：之后再出错不能重试，否则用户会看到重复内容。 */
        boolean emitted();

        ChatResponse result();
    }
}
