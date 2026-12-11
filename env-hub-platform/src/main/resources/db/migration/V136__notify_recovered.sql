-- 通知策略：报警恢复（数据回到正常、重新上线）时也通知，默认开
-- 兼容 H2（MySQL 模式）和 MySQL 8

ALTER TABLE eh_notify_policy ADD COLUMN notify_recovered BOOLEAN NOT NULL DEFAULT TRUE;
