package io.github.xiaowuiot.env.ai.model;

import lombok.Getter;

import java.io.Serial;
import java.time.Duration;

/**
 * 模型接口调用失败。信息里不带 key 和请求内容，只有状态码和对端返回的错误说明。
 */
@Getter
public class ModelCallException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    public enum Kind {
        /** 网络不通、连接被拒 */
        NETWORK,
        TIMEOUT,
        /** 对端返回非 2xx */
        HTTP,
        /** 响应解析失败 */
        PROTOCOL,
        /** 流式过程中对端发来 error 事件 */
        STREAM_ERROR
    }

    private final Kind kind;
    private final int status;
    private final boolean retryable;
    private final transient Duration retryAfter;

    public ModelCallException(Kind kind, int status, boolean retryable, String message, Duration retryAfter,
                              Throwable cause) {
        super(message, cause, false, false);
        this.kind = kind;
        this.status = status;
        this.retryable = retryable;
        this.retryAfter = retryAfter;
    }

    public static ModelCallException http(int status, String message, Duration retryAfter) {
        return new ModelCallException(Kind.HTTP, status, retryableStatus(status), message, retryAfter, null);
    }

    public static ModelCallException protocol(String message, Throwable cause) {
        return new ModelCallException(Kind.PROTOCOL, 0, false, message, null, cause);
    }

    /** 408 超时、409 冲突、425、429 限流、5xx（含 Claude 的 529 过载）可以重试；400 / 401 / 403 / 404 重试也没用。 */
    public static boolean retryableStatus(int status) {
        return status == 408 || status == 409 || status == 425 || status == 429 || status >= 500;
    }
}
