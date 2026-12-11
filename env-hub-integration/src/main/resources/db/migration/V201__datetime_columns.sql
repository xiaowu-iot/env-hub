-- 推送、开放接口表的时间列从 TIMESTAMP(3) 改成 DATETIME(3)，原因和做法同 V110（MySQL 的 TIMESTAMP 只到 2038 年）。
-- 放在本模块的脚本里：这几张表由 V200 建，平台的 V110 执行时还没有它们。

ALTER TABLE eh_push_target MODIFY COLUMN created_at DATETIME(3) NOT NULL;
ALTER TABLE eh_push_target MODIFY COLUMN updated_at DATETIME(3) NOT NULL;
ALTER TABLE eh_push_subscription MODIFY COLUMN created_at DATETIME(3) NOT NULL;
ALTER TABLE eh_push_subscription MODIFY COLUMN updated_at DATETIME(3) NOT NULL;
ALTER TABLE eh_push_outbox MODIFY COLUMN occurred_at DATETIME(3) NOT NULL;
ALTER TABLE eh_push_outbox MODIFY COLUMN next_attempt_at DATETIME(3) NOT NULL;
ALTER TABLE eh_push_outbox MODIFY COLUMN lease_until DATETIME(3);
ALTER TABLE eh_push_outbox MODIFY COLUMN created_at DATETIME(3) NOT NULL;
ALTER TABLE eh_push_outbox MODIFY COLUMN updated_at DATETIME(3) NOT NULL;
ALTER TABLE eh_push_stat_minute MODIFY COLUMN minute_at DATETIME(3) NOT NULL;
ALTER TABLE eh_push_stat_minute MODIFY COLUMN created_at DATETIME(3) NOT NULL;
ALTER TABLE eh_push_stat_minute MODIFY COLUMN updated_at DATETIME(3) NOT NULL;
ALTER TABLE eh_open_token MODIFY COLUMN expires_at DATETIME(3);
ALTER TABLE eh_open_token MODIFY COLUMN last_used_at DATETIME(3);
ALTER TABLE eh_open_token MODIFY COLUMN created_at DATETIME(3) NOT NULL;
ALTER TABLE eh_open_token MODIFY COLUMN updated_at DATETIME(3) NOT NULL;
