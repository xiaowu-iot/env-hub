-- 其他数据、现场机信息按到达时间清理过期数据（eh.data.other-retention-days）
CREATE INDEX idx_eh_other_data_received ON eh_other_data (received_at);
CREATE INDEX idx_eh_site_info_received ON eh_site_info (received_at);
