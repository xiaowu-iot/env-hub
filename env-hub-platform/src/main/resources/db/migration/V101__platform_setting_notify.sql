-- 平台：系统设置（页面上可以改的项，键的含义见 SettingKey）；通知（给人看的，不是数据推送）：渠道、策略、发送记录

CREATE TABLE eh_setting (
    id            BIGINT       NOT NULL PRIMARY KEY,
    setting_key   VARCHAR(64)  NOT NULL,
    setting_value TEXT,
    created_at    TIMESTAMP(3) NOT NULL,
    updated_at    TIMESTAMP(3) NOT NULL,
    version       BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT uk_eh_setting_key UNIQUE (setting_key)
);

CREATE TABLE eh_notify_channel (
    id            BIGINT       NOT NULL PRIMARY KEY,
    name          VARCHAR(64)  NOT NULL,
    channel_type  VARCHAR(16)  NOT NULL,
    -- 渠道配置 JSON（机器人地址、加签密钥、收件人……）
    config        TEXT         NOT NULL,
    enabled       BOOLEAN      NOT NULL DEFAULT TRUE,
    owner_org_id  BIGINT       NOT NULL,
    remark        VARCHAR(255),
    created_at    TIMESTAMP(3) NOT NULL,
    updated_at    TIMESTAMP(3) NOT NULL,
    version       BIGINT       NOT NULL DEFAULT 0
);

CREATE TABLE eh_notify_policy (
    id                BIGINT       NOT NULL PRIMARY KEY,
    name              VARCHAR(64)  NOT NULL,
    alarm_types       TEXT,
    min_level         INT          NOT NULL DEFAULT 1,
    org_ids           TEXT,
    channel_ids       TEXT         NOT NULL,
    quiet_start       VARCHAR(5),
    quiet_end         VARCHAR(5),
    -- 免打扰时段内，级别不低于它的仍然通知；0 表示时段内全部不发
    quiet_bypass_level INT         NOT NULL DEFAULT 4,
    throttle_minutes  INT          NOT NULL DEFAULT 10,
    title_template    VARCHAR(255),
    content_template  TEXT,
    notify_closed     BOOLEAN      NOT NULL DEFAULT FALSE,
    enabled           BOOLEAN      NOT NULL DEFAULT TRUE,
    owner_org_id      BIGINT       NOT NULL,
    remark            VARCHAR(255),
    created_at        TIMESTAMP(3) NOT NULL,
    updated_at        TIMESTAMP(3) NOT NULL,
    version           BIGINT       NOT NULL DEFAULT 0
);

CREATE TABLE eh_notify_record (
    id            BIGINT       NOT NULL PRIMARY KEY,
    policy_id     BIGINT,
    channel_id    BIGINT       NOT NULL,
    channel_type  VARCHAR(16)  NOT NULL,
    channel_name  VARCHAR(64),
    alarm_id      BIGINT,
    site_id       BIGINT,
    org_id        BIGINT,
    site_name     VARCHAR(64),
    mn            VARCHAR(24),
    alarm_type    VARCHAR(48),
    title         VARCHAR(255),
    content       TEXT,
    status        VARCHAR(16)  NOT NULL,
    attempts      INT          NOT NULL DEFAULT 0,
    error         VARCHAR(255),
    sent_at       TIMESTAMP(3) NOT NULL,
    created_at    TIMESTAMP(3) NOT NULL,
    updated_at    TIMESTAMP(3) NOT NULL,
    version       BIGINT       NOT NULL DEFAULT 0
);
CREATE INDEX idx_eh_notify_record_time ON eh_notify_record (sent_at);
CREATE INDEX idx_eh_notify_record_alarm ON eh_notify_record (alarm_id);
