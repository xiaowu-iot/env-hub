package io.github.xiaowuiot.env.integration;

import io.github.xiaowuiot.env.core.common.ErrorCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.experimental.Accessors;

/**
 * 平台互联错误码，40xxx 段：400xx 推送，401xx HJ 212 转发，402xx 开放接口。
 */
@Getter
@Accessors(fluent = true)
@RequiredArgsConstructor
public enum IntegrationError implements ErrorCode {

    NAME_EXISTS(40001, "名称已存在", 409),
    INVALID_CONFIG(40002, "配置不正确", 400),
    SCOPE_FORBIDDEN(40003, "所选站点范围超出了你的数据权限", 403),
    TARGET_NOT_FOUND(40004, "推送目标不存在", 404),
    OUTBOUND_DENIED(40005, "目标地址不允许连接", 400),

    OPEN_TOKEN_MISSING(40201, "缺少开放接口令牌", 401),
    OPEN_TOKEN_INVALID(40202, "开放接口令牌无效或已停用", 401),
    OPEN_TOKEN_EXPIRED(40203, "开放接口令牌已过期", 401),
    OPEN_IP_DENIED(40204, "请求来源不在令牌的 IP 白名单内", 403),
    OPEN_RATE_LIMITED(40205, "请求过于频繁，超过令牌限流", 429),
    OPEN_SCOPE_DENIED(40206, "令牌没有下发命令的权限", 403),

    FORWARD_TARGET_NOT_FOUND(40101, "上级平台不存在", 404),
    FORWARD_BINDING_NOT_FOUND(40102, "转发绑定不存在", 404),
    FORWARD_BINDING_EXISTS(40103, "这台数采仪已经绑定到这个上级平台", 409),
    FORWARD_OUTBOX_NOT_FOUND(40104, "转发记录不存在", 404),
    FORWARD_REPLAY_RAW(40105, "原样透传不能按时间段补发", 400),
    FORWARD_REPLAY_TOO_MANY(40106, "补发的数据太多，请缩短时间段", 400),
    FORWARD_DISABLED(40107, "上级平台已停用", 409);

    private final int code;
    private final String message;
    private final int httpStatus;
}
