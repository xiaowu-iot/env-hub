package io.github.xiaowuiot.env.platform.common;

import io.github.xiaowuiot.env.core.common.ErrorCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.experimental.Accessors;

/**
 * 平台业务错误码（20xxx）。
 */
@Getter
@Accessors(fluent = true)
@RequiredArgsConstructor
public enum PlatformError implements ErrorCode {

    // 认证 200xx
    BAD_CREDENTIALS(20001, "用户名或密码错误", 401),
    ACCOUNT_LOCKED(20002, "密码错误次数过多，账号已临时锁定", 423),
    ACCOUNT_DISABLED(20003, "账号已停用", 403),
    REFRESH_TOKEN_INVALID(20004, "登录已失效，请重新登录", 401),
    OLD_PASSWORD_MISMATCH(20005, "原密码不正确", 400),
    IP_THROTTLED(20006, "登录失败次数过多，请稍后再试", 429),

    // 组织 / 用户 201xx
    ORG_HAS_CHILDREN(20101, "组织下还有下级组织", 409),
    ORG_IN_USE(20102, "组织下还有用户、站点或数采仪", 409),
    ORG_MOVE_INTO_SELF(20103, "不能把组织移到自己或下级组织下面", 400),
    USERNAME_EXISTS(20104, "用户名已存在", 409),
    ROLE_BUILTIN(20105, "内置角色不能删除", 409),
    ROLE_CODE_EXISTS(20106, "角色编码已存在", 409),
    CANNOT_MODIFY_SELF(20107, "不能停用或删除自己的账号", 409),

    // 台账 202xx
    IN_USE(20207, "数据正在被使用，不能删除", 409),

    // 通知 205xx
    NOTIFY_CHANNEL_INVALID(20501, "通知渠道配置不正确", 400),
    NOTIFY_SEND_FAILED(20502, "通知发送失败", 502),
    NOTIFY_CHANNEL_IN_USE(20503, "通知渠道正在被通知策略使用", 409);

    private final int code;
    private final String message;
    private final int httpStatus;
}
