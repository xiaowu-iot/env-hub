package io.github.xiaowuiot.env.ai.model;

import java.time.Duration;
import java.util.Objects;

/**
 * 解密后的模型档案，只在内存里流转。{@link #toString()} 不输出 key，避免被日志带出去。
 *
 * @param baseUrl     接口地址；OpenAI 兼容填到 {@code /v1}，Claude 可以留空用官方地址
 * @param temperature 采样温度，空表示用模型默认值（Claude 新版接口不接受这个参数，会忽略）
 * @param timeout     单次调用的总超时
 * @param maxTokens   单次回答的最大 token
 */
public record ModelProfile(long id, String name, ChatProtocol protocol, String baseUrl, String apiKey, String model,
                           Double temperature, Duration timeout, int maxTokens) {

    public ModelProfile {
        Objects.requireNonNull(protocol, "protocol");
        Objects.requireNonNull(model, "model");
        timeout = timeout == null ? Duration.ofSeconds(60) : timeout;
        maxTokens = maxTokens <= 0 ? 4096 : maxTokens;
    }

    public boolean hasKey() {
        return apiKey != null && !apiKey.isBlank();
    }

    @Override
    public String toString() {
        return "ModelProfile[" + id + ", " + name + ", " + protocol + ", " + baseUrl + ", " + model
                + ", key=" + (hasKey() ? "******" : "无") + "]";
    }
}
