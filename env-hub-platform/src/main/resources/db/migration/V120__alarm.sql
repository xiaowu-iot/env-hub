-- 报警：规则和报警记录（详细设计 4.6）。处置只到确认 / 关闭。
-- 兼容 H2（MySQL 模式）和 MySQL 8，时间列 DATETIME(3) 存 UTC

CREATE TABLE eh_alarm_rule (
    id            BIGINT        NOT NULL PRIMARY KEY,
    name          VARCHAR(64)   NOT NULL,
    -- OVER_LIMIT / OFFLINE / FLAG_ABNORMAL / CONSTANT / JUMP / KEY_EXPIRING / FORWARD_DOWN / MISSING
    rule_type     VARCHAR(16)   NOT NULL,
    -- ALL 所属组织（含下级）的全部 / SITE 指定站点 / DAU 指定数采仪
    scope         VARCHAR(8)    NOT NULL,
    -- 站点或数采仪 ID，逗号分隔
    scope_ids     TEXT,
    -- 参数 JSON，按类型（见 /api/v1/alarm-rules/types）
    params        TEXT          NOT NULL,
    -- 1 提示 2 一般 3 严重
    alarm_level   INT           NOT NULL,
    enabled       BOOLEAN       NOT NULL DEFAULT TRUE,
    -- 内置规则：不能删除、不能改类型
    builtin       BOOLEAN       NOT NULL DEFAULT FALSE,
    owner_org_id  BIGINT        NOT NULL,
    created_by    VARCHAR(64),
    created_at    DATETIME(3)   NOT NULL,
    updated_at    DATETIME(3)   NOT NULL,
    version       BIGINT        NOT NULL DEFAULT 0
);

-- 同一规则 + 设备 + 因子没关闭的只有一条（alarm_key 相同），累计次数、更新最近值。
-- 报警引擎写 value 到 recovered_at 这几列；ack_* / close_* / status 由处置接口改（自动关闭除外），两边互不覆盖
CREATE TABLE eh_alarm (
    id            BIGINT        NOT NULL PRIMARY KEY,
    rule_id       BIGINT,
    rule_name     VARCHAR(64),
    alarm_type    VARCHAR(16)   NOT NULL,
    alarm_level   INT           NOT NULL,
    -- 规则 + 对象（数采仪 + 因子，或转发链路）
    alarm_key     VARCHAR(128)  NOT NULL,
    org_id        BIGINT,
    site_id       BIGINT,
    dau_id        BIGINT,
    mn            VARCHAR(24),
    factor_code   VARCHAR(16),
    -- 和设备无关的对象（转发链路）的显示名
    target_name   VARCHAR(64),
    alarm_value   VARCHAR(64),
    limit_value   VARCHAR(64),
    detail        VARCHAR(255),
    first_at      DATETIME(3)   NOT NULL,
    last_at       DATETIME(3)   NOT NULL,
    hits          INT           NOT NULL DEFAULT 1,
    -- OPEN / ACKED / CLOSED
    status        VARCHAR(8)    NOT NULL,
    recovered_at  DATETIME(3),
    ack_by        VARCHAR(64),
    ack_at        DATETIME(3),
    ack_remark    VARCHAR(255),
    close_by      VARCHAR(64),
    close_at      DATETIME(3),
    close_remark  VARCHAR(255),
    created_at    DATETIME(3)   NOT NULL,
    updated_at    DATETIME(3)   NOT NULL
);
CREATE INDEX idx_eh_alarm_first ON eh_alarm (first_at);
CREATE INDEX idx_eh_alarm_status ON eh_alarm (status, first_at);
CREATE INDEX idx_eh_alarm_site ON eh_alarm (site_id, first_at);
CREATE INDEX idx_eh_alarm_dau ON eh_alarm (dau_id, first_at);

-- 内置规则，默认启用；归默认组织（含下级，也就是全部）
INSERT INTO eh_alarm_rule (id, name, rule_type, scope, scope_ids, params, alarm_level, enabled, builtin, owner_org_id,
                           created_by, created_at, updated_at, version) VALUES
(120001, '实时数据超标', 'OVER_LIMIT', 'ALL', NULL,
 '{"period":"RTD","direction":"BOTH","consecutive":0,"autoClose":false}', 2, TRUE, TRUE, 1,
 'system', '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(120002, '离线 30 分钟', 'OFFLINE', 'ALL', NULL,
 '{"minutes":30,"basis":"CONNECTION","autoClose":false}', 2, TRUE, TRUE, 1,
 'system', '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(120003, '密钥 7 天内到期', 'KEY_EXPIRING', 'ALL', NULL,
 '{"days":7,"autoClose":true}', 1, TRUE, TRUE, 1,
 'system', '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(120004, '转发中断 10 分钟', 'FORWARD_DOWN', 'ALL', NULL,
 '{"minutes":10,"autoClose":false}', 2, TRUE, TRUE, 1,
 'system', '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0);
