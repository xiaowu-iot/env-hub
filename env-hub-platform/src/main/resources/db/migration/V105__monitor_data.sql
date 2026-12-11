-- 监测数据：日数据、统计数据的修改历史、其他数据、现场机信息
-- 实时数据（eh_rtd_yyyyMM）、分钟数据（eh_stat_minute_yyyyMM）、小时数据（eh_stat_hour_yyyy）按月 / 按年分表，
-- 由程序在首次写入时建表（DataTables），这里只建固定的表。兼容 H2（MySQL 模式）和 MySQL 8，时间列存 UTC

-- 日数据：按因子一行，同一数采仪、因子、时段只有一行，重复到达以后到的为准，旧值进 eh_stat_revision
CREATE TABLE eh_stat_day (
    dau_id          BIGINT         NOT NULL,
    site_id         BIGINT,
    factor_code     VARCHAR(16)    NOT NULL,
    -- 时段开始时间
    data_time       DATETIME(3)    NOT NULL,
    v_min           DECIMAL(18,6),
    v_avg           DECIMAL(18,6),
    v_max           DECIMAL(18,6),
    v_cou           DECIMAL(18,6),
    zs_min          DECIMAL(18,6),
    zs_avg          DECIMAL(18,6),
    zs_max          DECIMAL(18,6),
    -- 其余字段（Wc*、SampleTime 等）和解析不成数字的原值，JSON
    ext             TEXT,
    flag            VARCHAR(3),
    eflag           VARCHAR(3),
    refill          BOOLEAN        NOT NULL DEFAULT FALSE,
    -- UPLOAD 主动上传 / FETCH 补采回包
    source          VARCHAR(8)     NOT NULL,
    command_id      BIGINT,
    revision_count  INT            NOT NULL DEFAULT 0,
    received_at     DATETIME(3)    NOT NULL,
    updated_at      DATETIME(3)    NOT NULL,
    PRIMARY KEY (dau_id, factor_code, data_time)
);
CREATE INDEX idx_eh_stat_day_dau ON eh_stat_day (dau_id, data_time);
CREATE INDEX idx_eh_stat_day_site ON eh_stat_day (site_id, data_time);

-- 统计数据被覆盖前的旧值（补采覆盖、重复上传），按 period 区分分钟 / 小时 / 日
CREATE TABLE eh_stat_revision (
    id              BIGINT         NOT NULL PRIMARY KEY,
    period          VARCHAR(8)     NOT NULL,
    dau_id          BIGINT         NOT NULL,
    factor_code     VARCHAR(16)    NOT NULL,
    data_time       DATETIME(3)    NOT NULL,
    v_min           DECIMAL(18,6),
    v_avg           DECIMAL(18,6),
    v_max           DECIMAL(18,6),
    v_cou           DECIMAL(18,6),
    zs_min          DECIMAL(18,6),
    zs_avg          DECIMAL(18,6),
    zs_max          DECIMAL(18,6),
    ext             TEXT,
    flag            VARCHAR(3),
    eflag           VARCHAR(3),
    refill          BOOLEAN        NOT NULL DEFAULT FALSE,
    source          VARCHAR(8)     NOT NULL,
    command_id      BIGINT,
    received_at     DATETIME(3)    NOT NULL,
    -- 被哪次到达覆盖：时间、来源、补采命令
    revised_at      DATETIME(3)    NOT NULL,
    new_source      VARCHAR(8)     NOT NULL,
    new_command_id  BIGINT
);
CREATE INDEX idx_eh_stat_revision_key ON eh_stat_revision (dau_id, factor_code, data_time);

-- 其他数据：2013 原始数据、2021 运行状态、2041 运行时间、2052 噪声、2062 标样核查、2081 开机时间、2111 和工况、用电实时数据等，
-- 按 CN 区分，因子 → 字段 → 值原样存 JSON；同一数采仪、CN、DataTime 分几包到达时合并成一行
CREATE TABLE eh_other_data (
    id           BIGINT         NOT NULL PRIMARY KEY,
    dau_id       BIGINT         NOT NULL,
    site_id      BIGINT,
    cn           VARCHAR(4)     NOT NULL,
    data_time    DATETIME(3)    NOT NULL,
    received_at  DATETIME(3)    NOT NULL,
    refill       BOOLEAN        NOT NULL DEFAULT FALSE,
    data_json    TEXT           NOT NULL,
    CONSTRAINT uk_eh_other_data UNIQUE (dau_id, cn, data_time)
);

-- 现场机信息：3020 日志 / 状态 / 参数（按 i 编码第 3 位分类）、3019 设备唯一标识（info_type=SN）
-- info_id 存原始编码，显示时按数采仪的协议版本解释
CREATE TABLE eh_site_info (
    id           BIGINT          NOT NULL PRIMARY KEY,
    dau_id       BIGINT          NOT NULL,
    site_id      BIGINT,
    cn           VARCHAR(4)      NOT NULL,
    -- LOG / STATE / PARAM / SN / OTHER
    info_type    VARCHAR(8)      NOT NULL,
    pol_id       VARCHAR(16),
    info_id      VARCHAR(16)     NOT NULL,
    info_value   VARCHAR(2000),
    data_time    DATETIME(3)     NOT NULL,
    received_at  DATETIME(3)     NOT NULL
);
CREATE INDEX idx_eh_site_info_dau ON eh_site_info (dau_id, info_type, data_time);
