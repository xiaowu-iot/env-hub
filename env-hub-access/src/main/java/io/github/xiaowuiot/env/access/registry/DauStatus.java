package io.github.xiaowuiot.env.access.registry;

/**
 * 数采仪档案状态。
 */
public enum DauStatus {
    /** 2025 联网激活赋码中（1002 还没执行成功） */
    PENDING_ACTIVATION,
    /** 正常 */
    ACTIVE,
    /** 停用：数据一律不收，连接断开 */
    DISABLED
}
