-- 排放量计算值（HJ 212—2025 附录 D）：废水、废气站点的主要污染物和流量，每台数采仪每个因子每小时 / 每天一行，
-- 和设备上报的 Cou 并列存，便于核对。小时数据入库、补采、完整性重算后增量计算。
-- 兼容 H2（MySQL 模式）和 MySQL 8，时间列存 UTC

CREATE TABLE eh_emission_hour (
    dau_id        BIGINT         NOT NULL,
    factor_code   VARCHAR(16)    NOT NULL,
    -- 小时开始时间
    hour_at       DATETIME(3)    NOT NULL,
    site_id       BIGINT         NOT NULL,
    -- 参与计算的小时浓度（修正过的用修正值）；流量因子为小时平均流量
    avg_value     DECIMAL(18,6),
    -- 小时废水 / 废气量 m³
    volume        DECIMAL(18,6),
    -- COU 用上报的流量小时累计值 / AVG 用平均流量 × 1 小时
    volume_source VARCHAR(8),
    -- 计算的排放量（流量因子为按平均流量算的小时量），单位见 unit
    calc_cou      DECIMAL(18,6),
    -- 设备上报的 Cou
    reported_cou  DECIMAL(18,6),
    unit          VARCHAR(32),
    -- 算法：D.5 废水 / GAS 废气浓度 × 流量 / FLOW 流量
    method        VARCHAR(16)    NOT NULL,
    -- 这一小时的有效性（同 eh_validity_hour.status）
    status        VARCHAR(16)    NOT NULL,
    calc_at       DATETIME(3)    NOT NULL,
    PRIMARY KEY (dau_id, factor_code, hour_at)
);
CREATE INDEX idx_eh_emission_hour_site ON eh_emission_hour (site_id, hour_at);

CREATE TABLE eh_emission_day (
    dau_id          BIGINT         NOT NULL,
    factor_code     VARCHAR(16)    NOT NULL,
    -- 当天 0 点（业务时区）
    day_at          DATETIME(3)    NOT NULL,
    site_id         BIGINT         NOT NULL,
    -- 日均值：废水污染物按水量加权（D.7），其余算术平均
    avg_value       DECIMAL(18,6),
    -- 参与计算的小时水量 / 气量之和 m³
    volume          DECIMAL(18,6),
    -- 日排放量（D.6，有效小时累加）；流量因子为日排水 / 排气量（D.4）
    calc_cou        DECIMAL(18,6),
    -- 设备上报的日数据 Cou、Avg
    reported_cou    DECIMAL(18,6),
    reported_avg    DECIMAL(18,6),
    unit            VARCHAR(32),
    -- D.6/D.7 废水 / GAS 废气 / FLOW 流量
    method          VARCHAR(16)    NOT NULL,
    -- 参与计算的小时数 n
    hours           INT            NOT NULL,
    -- FALSE：当天没有有效小时，按 8.1.1 e）/ 8.2.1 d）用全部无效数据算的
    from_valid_data BOOLEAN        NOT NULL,
    -- 日数据有效性（表 G.1 / G.2：有效小时不少于应获得的 75%）：VALID / INVALID / STOPPED
    status          VARCHAR(16)    NOT NULL,
    calc_at         DATETIME(3)    NOT NULL,
    PRIMARY KEY (dau_id, factor_code, day_at)
);
CREATE INDEX idx_eh_emission_day_site ON eh_emission_day (site_id, day_at);
