package io.github.xiaowuiot.env.ai.model;

import tools.jackson.databind.JsonNode;

/**
 * 模型原样返回的助手消息内容（Claude 的 content 数组）。多轮工具调用时必须原样带回：
 * 里面的思考块带签名，改动或丢掉会让下一轮请求被拒。换了协议（档案切换）时不再使用，按文字 + 工具调用重建。
 */
public record NativeContent(ChatProtocol protocol, JsonNode content) {
}
