-- 推送订阅按因子、周期过滤：数据类型用事件类型编码（data.rtd、data.stat……），统计数据的周期单独选
ALTER TABLE eh_push_subscription ADD COLUMN factor_codes TEXT;
ALTER TABLE eh_push_subscription ADD COLUMN periods VARCHAR(32);
