-- 台账：站点、数采仪、密钥、监测设备、因子字典、站点因子、未登记 / 待激活设备
-- 兼容 H2（MySQL 模式）和 MySQL 8；时间列存 UTC。密钥、访问密码只存主密钥加密后的密文（enc:v1:...）

CREATE TABLE eh_site (
    id          BIGINT        NOT NULL PRIMARY KEY,
    org_id      BIGINT        NOT NULL,
    name        VARCHAR(64)   NOT NULL,
    code        VARCHAR(64),
    -- WASTEWATER 废水排口、WASTEGAS 废气排口、AIR 环境空气、WATER 地表水、NOISE 噪声、DUST 扬尘、OTHER
    site_type   VARCHAR(16)   NOT NULL,
    -- 默认系统编码（表 7），新数采仪继承
    st          VARCHAR(2),
    lng         DECIMAL(10,6),
    lat         DECIMAL(10,6),
    address     VARCHAR(255),
    contact     VARCHAR(32),
    phone       VARCHAR(32),
    permit_no   VARCHAR(64),
    outlet_qr   VARCHAR(255),
    remark      VARCHAR(255),
    created_at  TIMESTAMP(3)  NOT NULL,
    updated_at  TIMESTAMP(3)  NOT NULL,
    version     BIGINT        NOT NULL DEFAULT 0
);
CREATE INDEX idx_eh_site_org ON eh_site (org_id);

CREATE TABLE eh_dau (
    id                    BIGINT        NOT NULL PRIMARY KEY,
    site_id               BIGINT,
    -- 2025 待激活时为空
    mn                    VARCHAR(24),
    -- AUTO / 2005 / 2017 / 2025
    protocol_version      VARCHAR(8)    NOT NULL DEFAULT 'AUTO',
    detected_version      VARCHAR(8),
    st                    VARCHAR(2),
    password_enc          VARCHAR(255),
    -- NONE / OPTIONAL / REQUIRED
    encrypt_mode          VARCHAR(16)   NOT NULL DEFAULT 'NONE',
    comm_type             VARCHAR(16),
    timeout_sec           INT,
    retries               INT,
    rtd_interval          INT,
    min_interval          INT,
    hw_sn                 VARCHAR(64),
    cpuid                 VARCHAR(64),
    mac                   VARCHAR(128),
    -- PENDING_ACTIVATION / ACTIVE / DISABLED
    status                VARCHAR(24)   NOT NULL DEFAULT 'ACTIVE',
    activated_at          TIMESTAMP(3),
    -- KEEP 保留并提示 / DROP
    unknown_factor_policy VARCHAR(16)   NOT NULL DEFAULT 'KEEP',
    auto_created          BOOLEAN       NOT NULL DEFAULT FALSE,
    remark                VARCHAR(255),
    created_at            TIMESTAMP(3)  NOT NULL,
    updated_at            TIMESTAMP(3)  NOT NULL,
    version               BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT uk_eh_dau_mn UNIQUE (mn)
);
CREATE INDEX idx_eh_dau_site ON eh_dau (site_id);
CREATE INDEX idx_eh_dau_hw ON eh_dau (hw_sn);

-- 每台数采仪：INITIAL 初始密钥、CURRENT 当前密钥、PREVIOUS 上一把（retired_at 之前还能用来解晚到的数据）
CREATE TABLE eh_dau_key (
    id              BIGINT        NOT NULL PRIMARY KEY,
    dau_id          BIGINT        NOT NULL,
    kind            VARCHAR(16)   NOT NULL,
    key_enc         VARCHAR(255)  NOT NULL,
    -- SHA-256(密钥) 前 8 位十六进制
    fingerprint     VARCHAR(8)    NOT NULL,
    -- 报文里的 SKCreateTime 原样
    sk_create_time  VARCHAR(17),
    expires_at      TIMESTAMP(3),
    retired_at      TIMESTAMP(3),
    created_by      VARCHAR(64),
    created_at      TIMESTAMP(3)  NOT NULL,
    updated_at      TIMESTAMP(3)  NOT NULL,
    version         BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT uk_eh_dau_key_kind UNIQUE (dau_id, kind)
);

CREATE TABLE eh_instrument (
    id            BIGINT          NOT NULL PRIMARY KEY,
    dau_id        BIGINT          NOT NULL,
    -- 设备唯一标识（3019，表 6）
    sn            VARCHAR(24)     NOT NULL,
    factor_code   VARCHAR(16),
    vendor        VARCHAR(64),
    model         VARCHAR(64),
    range_upper   DECIMAL(18,6),
    range_lower   DECIMAL(18,6),
    installed_at  TIMESTAMP(3),
    created_at    TIMESTAMP(3)    NOT NULL,
    updated_at    TIMESTAMP(3)    NOT NULL,
    version       BIGINT          NOT NULL DEFAULT 0,
    CONSTRAINT uk_eh_instrument_sn UNIQUE (sn)
);
CREATE INDEX idx_eh_instrument_dau ON eh_instrument (dau_id);

-- 因子字典：两版（2017 / 2025）分别存，同一编码在两版里含义可能不同（i13005 等）。builtin 的启动时从协议库导入，只读
CREATE TABLE eh_factor (
    id            BIGINT        NOT NULL PRIMARY KEY,
    std_version   VARCHAR(8)    NOT NULL,
    code          VARCHAR(16)   NOT NULL,
    -- 协议库 Hj212Factors.Category 的枚举名：WATER / GAS / NOISE / WASTEWATER_PROCESS / WASTE_GAS_PROCESS / SITE_INFO / ELECTRICITY / PRODUCTION / OTHER
    category      VARCHAR(32)   NOT NULL,
    name_zh       VARCHAR(128)  NOT NULL,
    name_en       VARCHAR(128),
    unit          VARCHAR(32),
    cou_unit      VARCHAR(32),
    data_type     VARCHAR(32),
    code_2005     VARCHAR(16),
    builtin       BOOLEAN       NOT NULL DEFAULT FALSE,
    enabled       BOOLEAN       NOT NULL DEFAULT TRUE,
    created_at    TIMESTAMP(3)  NOT NULL,
    updated_at    TIMESTAMP(3)  NOT NULL,
    version       BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT uk_eh_factor_code UNIQUE (std_version, code)
);

CREATE TABLE eh_site_factor (
    id              BIGINT          NOT NULL PRIMARY KEY,
    site_id         BIGINT          NOT NULL,
    factor_code     VARCHAR(16)     NOT NULL,
    unit            VARCHAR(32),
    decimals        INT,
    upper_limit     DECIMAL(18,6),
    lower_limit     DECIMAL(18,6),
    -- RAW 实测 / ZS 折算
    limit_type      VARCHAR(8)      NOT NULL DEFAULT 'RAW',
    consecutive_n   INT             NOT NULL DEFAULT 1,
    emission        BOOLEAN         NOT NULL DEFAULT FALSE,
    enabled         BOOLEAN         NOT NULL DEFAULT TRUE,
    created_at      TIMESTAMP(3)    NOT NULL,
    updated_at      TIMESTAMP(3)    NOT NULL,
    version         BIGINT          NOT NULL DEFAULT 0,
    CONSTRAINT uk_eh_site_factor UNIQUE (site_id, factor_code)
);

-- 未登记（kind=UNKNOWN，按 MN）和待激活（kind=ACTIVATION，按硬件序号，MN 为空）的设备
CREATE TABLE eh_pending_device (
    id             BIGINT        NOT NULL PRIMARY KEY,
    kind           VARCHAR(16)   NOT NULL,
    mn             VARCHAR(24),
    hw_sn          VARCHAR(64),
    cpuid          VARCHAR(64),
    mac            VARCHAR(128),
    protocol_ver   VARCHAR(8),
    remote_addr    VARCHAR(64),
    connection_id  VARCHAR(128),
    -- 当时的未登记策略：PENDING / REJECT
    policy         VARCHAR(16),
    first_seen     TIMESTAMP(3)  NOT NULL,
    last_seen      TIMESTAMP(3)  NOT NULL,
    frame_count    BIGINT        NOT NULL DEFAULT 0,
    last_frame     TEXT,
    -- NEW / IGNORED / REGISTERED
    status         VARCHAR(16)   NOT NULL DEFAULT 'NEW',
    created_at     TIMESTAMP(3)  NOT NULL,
    updated_at     TIMESTAMP(3)  NOT NULL,
    version        BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT uk_eh_pending_mn UNIQUE (kind, mn),
    CONSTRAINT uk_eh_pending_hw UNIQUE (kind, hw_sn)
);
CREATE INDEX idx_eh_pending_status ON eh_pending_device (kind, status, last_seen);
