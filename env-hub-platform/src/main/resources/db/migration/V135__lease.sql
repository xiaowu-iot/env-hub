-- 平台节点之间的租约：报警引擎、完整性补算、补采调度、保留期清理这类全平台只跑一份的活，由持有租约的节点跑
-- 兼容 H2（MySQL 模式）和 MySQL 8，时间列存 UTC

CREATE TABLE eh_lease (
    -- 租约名，如 alarm-engine、backfill
    name        VARCHAR(64)   NOT NULL PRIMARY KEY,
    -- 持有节点（主机名#节点号）
    holder      VARCHAR(160)  NOT NULL,
    -- 到期时间：持有者到期前没续约，别的节点可以接管
    expires_at  DATETIME(3)   NOT NULL,
    updated_at  DATETIME(3)   NOT NULL
);
