-- 数据完整性：每台数采仪、每个启用的站点因子、每小时一个状态（按小时数据和数据标记算，缺数的标 MISSING）
-- 兼容 H2（MySQL 模式）和 MySQL 8，时间列存 UTC

CREATE TABLE eh_validity_hour (
    dau_id       BIGINT         NOT NULL,
    factor_code  VARCHAR(16)    NOT NULL,
    -- 小时开始时间
    hour_at      DATETIME(3)    NOT NULL,
    site_id      BIGINT         NOT NULL,
    -- VALID / INVALID / STOPPED / MISSING
    status       VARCHAR(8)     NOT NULL,
    -- 判定依据：小时数据的标记，或缺数
    reason       VARCHAR(64),
    calc_at      DATETIME(3)    NOT NULL,
    PRIMARY KEY (dau_id, factor_code, hour_at)
);
CREATE INDEX idx_eh_validity_site ON eh_validity_hour (site_id, hour_at);
