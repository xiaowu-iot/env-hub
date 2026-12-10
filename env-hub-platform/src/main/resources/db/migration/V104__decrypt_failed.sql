-- 密钥不同步排查：抓到的报文标出"密文解不开"，设备状态记最近一次解密失败的时间

ALTER TABLE eh_raw_frame ADD COLUMN decrypt_failed BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE eh_device_state ADD COLUMN decrypt_failed_at TIMESTAMP(3);
