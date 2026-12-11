-- 数采仪登记、启用、停用记录：数据完整性按它还原停用区间（停用期间不记缺数，停用之前的小时照常算）
-- 兼容 H2（MySQL 模式）和 MySQL 8，时间列存 UTC

CREATE TABLE eh_dau_status_log (
    id          BIGINT        NOT NULL PRIMARY KEY,
    dau_id      BIGINT        NOT NULL,
    -- REGISTER 登记 / ENABLE 启用 / DISABLE 停用
    action      VARCHAR(16)   NOT NULL,
    -- 变更后的状态：ACTIVE / DISABLED
    status      VARCHAR(24)   NOT NULL,
    changed_at  DATETIME(3)   NOT NULL,
    operator    VARCHAR(64)
);
CREATE INDEX idx_eh_dau_status_log ON eh_dau_status_log (dau_id, changed_at);
