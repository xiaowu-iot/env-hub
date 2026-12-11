-- 保留期清理按时间删的列：没有能用上的索引的补上
CREATE INDEX idx_eh_online_log_offline ON eh_online_log (offline_at);
CREATE INDEX idx_eh_stat_revision_time ON eh_stat_revision (revised_at);
CREATE INDEX idx_eh_pending_seen ON eh_pending_device (last_seen);
CREATE INDEX idx_eh_alarm_closed ON eh_alarm (status, close_at);
CREATE INDEX idx_eh_validity_hour_time ON eh_validity_hour (hour_at);
CREATE INDEX idx_eh_emission_hour_time ON eh_emission_hour (hour_at);
CREATE INDEX idx_eh_emission_day_time ON eh_emission_day (day_at);
CREATE INDEX idx_eh_auth_session_expires ON eh_auth_session (expires_at);
