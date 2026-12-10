package io.github.xiaowuiot.env.core.common;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 统一接口返回结构。{@code code == 0} 表示成功，其余取值见 {@link ErrorCode}。
 *
 * @param code    结果码
 * @param message 说明，成功时为 {@code "ok"}
 * @param data    数据，失败时为空
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiResponse<T>(int code, String message, T data) {

    public static final int OK = 0;

    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(OK, "ok", data);
    }

    public static ApiResponse<Void> ok() {
        return new ApiResponse<>(OK, "ok", null);
    }

    public static <T> ApiResponse<T> fail(ErrorCode error) {
        return new ApiResponse<>(error.code(), error.message(), null);
    }

    public static <T> ApiResponse<T> fail(ErrorCode error, String message) {
        return new ApiResponse<>(error.code(), message, null);
    }

    public boolean success() {
        return code == OK;
    }
}
