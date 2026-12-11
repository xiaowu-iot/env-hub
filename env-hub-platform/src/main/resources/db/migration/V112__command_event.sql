-- 命令时间线：一条命令从发出到结束的每一步（发出、重发、9011、回传数据、9012、超时、出错），命令中心按时间显示。
-- 接入节点写，平台只读。回传数据每条命令最多记 200 条（统计数据只记 DataTime 和因子数，参数类记字段）。

CREATE TABLE eh_command_event (
    id          BIGINT        NOT NULL PRIMARY KEY,
    command_id  BIGINT        NOT NULL,
    at          DATETIME(3)   NOT NULL,
    -- SENT / RESENT / QN_RTN / DATA / EXE_RTN / TIMEOUT / ERROR
    kind        VARCHAR(16)   NOT NULL,
    summary     VARCHAR(255),
    -- 字段 → 值（JSON）；新密钥、新密码打码
    data        TEXT
);
CREATE INDEX idx_eh_command_event ON eh_command_event (command_id, at);
