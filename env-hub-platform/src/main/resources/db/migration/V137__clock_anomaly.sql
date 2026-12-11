-- 设备状态记下最近一次时钟异常：上行数据的 DataTime 超出合理范围（未来时间超过容差，或早于下限）时数据不入库，
-- 这里记收到的时间和那个 DataTime，诊断据此提示校时
-- 兼容 H2（MySQL 模式）和 MySQL 8，时间列存 UTC

ALTER TABLE eh_device_state ADD COLUMN clock_anomaly_at DATETIME(3);

ALTER TABLE eh_device_state ADD COLUMN clock_anomaly_value VARCHAR(32);
