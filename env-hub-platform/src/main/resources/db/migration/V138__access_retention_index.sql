-- 接入层流水表按保留期清理：上下线记录按下线时间删，补一个索引
-- 兼容 H2（MySQL 模式）和 MySQL 8

CREATE INDEX idx_eh_online_log_offline ON eh_online_log (offline_at);
