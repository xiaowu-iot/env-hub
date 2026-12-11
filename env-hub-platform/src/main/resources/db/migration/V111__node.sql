-- 节点心跳：每个进程定时写一行（节点号、角色、主密钥指纹），平台监控据此列出各节点、核对主密钥是否一致。
-- 接入、平台分开部署时两边要用同一个主密钥文件，指纹不一致说明一边写的密文另一边解不开。

CREATE TABLE eh_node (
    -- 主机名:进程号
    instance_id    VARCHAR(160)  NOT NULL PRIMARY KEY,
    node_id        INT           NOT NULL,
    host_name      VARCHAR(128),
    pid            BIGINT,
    -- 启用的角色，逗号分隔
    roles          VARCHAR(64),
    -- SHA-256(主密钥) 前 8 位十六进制
    master_key_fp  VARCHAR(8),
    started_at     DATETIME(3)   NOT NULL,
    last_seen      DATETIME(3)   NOT NULL
);
