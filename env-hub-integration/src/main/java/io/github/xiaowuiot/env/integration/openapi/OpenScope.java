package io.github.xiaowuiot.env.integration.openapi;

/**
 * 开放令牌的权限。
 */
public enum OpenScope {
    /** 只读：站点、数采仪、监测数据、报警 */
    READ_ONLY,
    /** 只读 + 下发命令 */
    COMMAND
}
