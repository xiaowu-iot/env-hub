-- HJ 212 转发：上级平台、转发绑定、转发队列。时间列 DATETIME(3) 存 UTC

-- 上级 HJ 212 平台
CREATE TABLE eh_forward_target (
    id               BIGINT        NOT NULL PRIMARY KEY,
    name             VARCHAR(64)   NOT NULL,
    host             VARCHAR(255)  NOT NULL,
    port             INT           NOT NULL,
    -- RAW 原样透传 / REBUILD 重组
    mode             VARCHAR(8)    NOT NULL,
    -- 2017 / 2025；原样透传跟随设备，存 AUTO
    target_version   VARCHAR(8)    NOT NULL,
    -- 目标要求加密（2025）：用绑定里的上级密钥 SM4 加密
    encrypt          BOOLEAN       NOT NULL DEFAULT FALSE,
    -- RTD、MINUTE、HOUR、DAY、OTHER，逗号分隔
    data_types       VARCHAR(64)   NOT NULL,
    -- Flag 的 D 位置 1，等上级回 9014 才算成功
    wait_ack         BOOLEAN       NOT NULL DEFAULT TRUE,
    -- 9015 心跳间隔（秒），0 不发；只对 2025 目标
    heartbeat_sec    INT           NOT NULL DEFAULT 60,
    -- PER_DEVICE 每台数采仪一条连接 / SHARED 所有数采仪共用一条连接
    link_mode        VARCHAR(16)   NOT NULL DEFAULT 'PER_DEVICE',
    -- 等 9014 的超时（秒），超时原样重发
    ack_timeout_sec  INT           NOT NULL DEFAULT 10,
    -- 一轮里超时后原样重发几次（不含第一次）
    resend_count     INT           NOT NULL DEFAULT 2,
    -- 失败多少轮进死信
    max_attempts     INT           NOT NULL DEFAULT 10,
    -- 积压上限（条），超过时丢最旧的
    backlog_limit    INT           NOT NULL DEFAULT 100000,
    -- 因积压超上限累计丢弃的条数
    dropped          BIGINT        NOT NULL DEFAULT 0,
    enabled          BOOLEAN       NOT NULL DEFAULT TRUE,
    remark           VARCHAR(255),
    created_at       DATETIME(3)   NOT NULL,
    updated_at       DATETIME(3)   NOT NULL,
    version          BIGINT        NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX uk_eh_forward_target_name ON eh_forward_target (name);

-- 转发绑定：本平台的数采仪 → 上级平台上的身份
CREATE TABLE eh_forward_binding (
    id                    BIGINT        NOT NULL PRIMARY KEY,
    target_id             BIGINT        NOT NULL,
    dau_id                BIGINT        NOT NULL,
    -- 重组时换成的上级 MN；原样透传为空（用设备自己的 MN）
    upstream_mn           VARCHAR(24),
    -- 上级访问密码、通信密钥，enc:v2 加密（附加认证数据绑定本行）
    upstream_pw_enc       VARCHAR(255),
    upstream_key_enc      VARCHAR(255),
    upstream_key_fp       VARCHAR(16),
    -- 当前上级密钥的创建时间（1014 的 SKCreateTime 原样）
    upstream_key_created  VARCHAR(17),
    -- 上级 1014 换钥后保留的上一把密钥，到 prev_key_until 为止
    upstream_prev_key_enc VARCHAR(255),
    prev_key_until        DATETIME(3),
    -- 上级系统编码 ST，为空时用数采仪登记的
    upstream_st           VARCHAR(2),
    -- 只转这些因子（重组后的编码），逗号分隔，空表示全部
    factor_filter         VARCHAR(1024),
    -- 因子编码对照 JSON {"原编码":"新编码"}
    code_map              VARCHAR(2048),
    -- 只转这些数据类型，空表示跟随上级平台的配置
    data_types            VARCHAR(64),
    enabled               BOOLEAN       NOT NULL DEFAULT TRUE,
    created_at            DATETIME(3)   NOT NULL,
    updated_at            DATETIME(3)   NOT NULL,
    version               BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT uk_eh_forward_binding UNIQUE (target_id, dau_id)
);
CREATE INDEX idx_eh_forward_binding_dau ON eh_forward_binding (dau_id);

-- 转发队列：每个上级平台独立，每台数采仪按数据时间顺序发
CREATE TABLE eh_forward_outbox (
    id                BIGINT        NOT NULL PRIMARY KEY,
    target_id         BIGINT        NOT NULL,
    binding_id        BIGINT        NOT NULL,
    dau_id            BIGINT        NOT NULL,
    -- 本平台的 MN
    mn                VARCHAR(24),
    upstream_mn       VARCHAR(24),
    cn                VARCHAR(4)    NOT NULL,
    data_type         VARCHAR(8)    NOT NULL,
    data_time         DATETIME(3)   NOT NULL,
    -- 待发的数据段明文（不含 ##、长度、CRC），访问密码已换成 ******，发送时再填上；密钥不进这张表
    frame             TEXT          NOT NULL,
    -- 原样透传：设备发来的是 SM4 密文，发送时用设备的当前密钥重新加密
    device_encrypted  BOOLEAN       NOT NULL DEFAULT FALSE,
    -- 补发：发送时目标为 2025 就带 RF=1、用新 QN
    refill            BOOLEAN       NOT NULL DEFAULT FALSE,
    -- PENDING 积压 / SENT 已发送 / ACKED 已确认 / FAILED 失败待重试 / DEAD 死信
    status            VARCHAR(8)    NOT NULL,
    attempts          INT           NOT NULL DEFAULT 0,
    next_at           DATETIME(3)   NOT NULL,
    last_error        VARCHAR(255),
    -- 最近一次发送用的 QN（分包时是第一包的）
    qn                VARCHAR(20),
    sent_at           DATETIME(3),
    acked_at          DATETIME(3),
    created_at        DATETIME(3)   NOT NULL,
    updated_at        DATETIME(3)   NOT NULL
);
CREATE INDEX idx_eh_forward_outbox_lane ON eh_forward_outbox (binding_id, status, data_time);
CREATE INDEX idx_eh_forward_outbox_target ON eh_forward_outbox (target_id, status, sent_at);
CREATE INDEX idx_eh_forward_outbox_created ON eh_forward_outbox (target_id, created_at);
CREATE INDEX idx_eh_forward_outbox_updated ON eh_forward_outbox (status, updated_at);
