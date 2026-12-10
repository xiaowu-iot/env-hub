-- 状态与运维：设备状态、上下线记录、命令记录、临时抓包
-- 这几张表由接入节点写（JdbcTemplate），平台只读；兼容 H2（MySQL 模式）和 MySQL 8，时间列存 UTC

CREATE TABLE eh_device_state (
    dau_id            BIGINT        NOT NULL PRIMARY KEY,
    online            BOOLEAN       NOT NULL DEFAULT FALSE,
    last_seen         TIMESTAMP(3),
    connected_at      TIMESTAMP(3),
    remote_addr       VARCHAR(64),
    connection_count  INT           NOT NULL DEFAULT 0,
    protocol_version  VARCHAR(8),
    encrypted         BOOLEAN       NOT NULL DEFAULT FALSE,
    last_rtd_at       TIMESTAMP(3),
    last_minute_at    TIMESTAMP(3),
    last_hour_at      TIMESTAMP(3),
    last_day_at       TIMESTAMP(3),
    key_expires_at    TIMESTAMP(3),
    -- 密钥进入到期提醒期（eh.hj212.key.remind-days）
    key_expiring      BOOLEAN       NOT NULL DEFAULT FALSE,
    -- 2081 上传的开机时间
    boot_at           TIMESTAMP(3),
    clock_offset_ms   BIGINT,
    updated_at        TIMESTAMP(3)  NOT NULL
);

CREATE TABLE eh_online_log (
    id          BIGINT        NOT NULL PRIMARY KEY,
    dau_id      BIGINT        NOT NULL,
    connection_id VARCHAR(64),
    remote_addr VARCHAR(64),
    online_at   TIMESTAMP(3)  NOT NULL,
    offline_at  TIMESTAMP(3),
    reason      VARCHAR(128)
);
CREATE INDEX idx_eh_online_log_dau ON eh_online_log (dau_id, online_at);

CREATE TABLE eh_command_record (
    id           BIGINT        NOT NULL PRIMARY KEY,
    dau_id       BIGINT,
    mn           VARCHAR(24)   NOT NULL,
    cn           VARCHAR(4)    NOT NULL,
    qn           VARCHAR(20),
    std_version  VARCHAR(8),
    -- 下发参数 JSON；新密钥 NewSK 打码
    payload      TEXT,
    -- SENT / ACCEPTED / REJECTED / RECEIVING / SUCCESS / FAILED / TIMEOUT / ERROR
    status       VARCHAR(16)   NOT NULL,
    qn_rtn       INT,
    exe_rtn      INT,
    attempts     INT           NOT NULL DEFAULT 0,
    data_count   INT           NOT NULL DEFAULT 0,
    error        VARCHAR(500),
    -- WEB / API / AI / AUTO
    source       VARCHAR(8)    NOT NULL,
    operator     VARCHAR(64),
    sent_at      TIMESTAMP(3)  NOT NULL,
    accepted_at  TIMESTAMP(3),
    finished_at  TIMESTAMP(3)
);
CREATE INDEX idx_eh_command_dau ON eh_command_record (dau_id, sent_at);
CREATE INDEX idx_eh_command_time ON eh_command_record (sent_at);

-- 临时抓包：一台数采仪一段时间内收发的全部报文写进 eh_raw_frame，默认 24 小时后清理
CREATE TABLE eh_raw_capture (
    id           BIGINT        NOT NULL PRIMARY KEY,
    dau_id       BIGINT        NOT NULL,
    mn           VARCHAR(24)   NOT NULL,
    started_at   TIMESTAMP(3)  NOT NULL,
    ends_at      TIMESTAMP(3)  NOT NULL,
    max_frames   INT           NOT NULL,
    frame_count  INT           NOT NULL DEFAULT 0,
    created_by   VARCHAR(64),
    created_at   TIMESTAMP(3)  NOT NULL
);
CREATE INDEX idx_eh_raw_capture_end ON eh_raw_capture (ends_at);

CREATE TABLE eh_raw_frame (
    id           BIGINT        NOT NULL PRIMARY KEY,
    capture_id   BIGINT        NOT NULL,
    -- UP / DOWN
    direction    VARCHAR(4)    NOT NULL,
    frame        TEXT          NOT NULL,
    cn           VARCHAR(4),
    crc_ok       BOOLEAN       NOT NULL,
    decrypted    BOOLEAN       NOT NULL,
    received_at  TIMESTAMP(3)  NOT NULL
);
CREATE INDEX idx_eh_raw_frame_capture ON eh_raw_frame (capture_id, id);
