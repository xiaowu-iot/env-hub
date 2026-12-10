package io.github.xiaowuiot.env.core.common;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.experimental.Accessors;

@Getter
@Accessors(fluent = true)
@RequiredArgsConstructor
public enum CommonError implements ErrorCode {

    BAD_REQUEST(400, "请求参数不正确", 400),
    UNAUTHORIZED(401, "未登录或登录已过期", 401),
    FORBIDDEN(403, "没有权限", 403),
    NOT_FOUND(404, "数据不存在", 404),
    CONFLICT(409, "数据已存在或已被修改", 409),
    TOO_MANY_REQUESTS(429, "请求过于频繁", 429),
    INTERNAL(500, "服务器内部错误", 500),
    UNAVAILABLE(503, "功能未启用或暂不可用", 503),

    DEVICE_OFFLINE(10001, "数采仪不在线", 409),
    COMMAND_TIMEOUT(10002, "数采仪应答超时", 504),
    COMMAND_REJECTED(10003, "数采仪拒绝执行", 409),
    COMMAND_UNSUPPORTED(10004, "数采仪不支持该命令", 409);

    private final int code;
    private final String message;
    private final int httpStatus;
}
