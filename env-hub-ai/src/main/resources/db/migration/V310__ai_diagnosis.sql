-- AI 辅助：接入诊断、数据异常研判的结果存档（详细设计 4.8）。结论由规则算出，模型只写讲解。
-- 结论里没有访问密码和密钥。兼容 H2（MySQL 模式）和 MySQL 8，时间列 DATETIME(3) 存 UTC

CREATE TABLE eh_ai_diagnosis (
    id                  BIGINT        NOT NULL PRIMARY KEY,
    -- ACCESS 接入诊断 / ANOMALY 数据异常研判
    kind                VARCHAR(16)   NOT NULL,
    dau_id              BIGINT,
    site_id             BIGINT,
    -- 做诊断时数采仪 / 站点所属的组织，按它过滤数据范围；没挂站点的为空，只有不受限的用户能看
    org_id              BIGINT,
    factor_code         VARCHAR(16),
    -- 接入诊断：最严重的级别 OK / WARN / ERROR；异常研判：倾向 INSTRUMENT / PROCESS / UNCERTAIN
    outcome             VARCHAR(16)   NOT NULL,
    verdict             VARCHAR(255),
    -- 完整结论 JSON（同接口返回）
    result              TEXT          NOT NULL,
    narrative           TEXT,
    narrative_by_model  BOOLEAN       NOT NULL DEFAULT FALSE,
    created_by          VARCHAR(64),
    created_at          DATETIME(3)   NOT NULL
);
CREATE INDEX idx_eh_ai_diagnosis_time ON eh_ai_diagnosis (created_at);
CREATE INDEX idx_eh_ai_diagnosis_dau ON eh_ai_diagnosis (dau_id, created_at);
CREATE INDEX idx_eh_ai_diagnosis_site ON eh_ai_diagnosis (site_id, created_at);
