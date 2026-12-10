package io.github.xiaowuiot.env.core.config;

/**
 * 进程角色。同一个 jar 按 {@code eh.roles} 启用不同角色，默认全部启用（单机模式）。
 * AI 与 Agent 跟随平台角色，不单独设角色。
 */
public enum HubRole {
    /** 数采仪接入：HJ 212 TCP 服务、附录 H 文件上传 */
    ACCESS,
    /** Web 平台：后台接口、WebSocket、数据入库、报警判断 */
    PLATFORM,
    /** 平台互联：HJ 212 转发、数据推送、开放接口 */
    INTEGRATION
}
