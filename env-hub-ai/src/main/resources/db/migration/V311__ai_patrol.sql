-- 运维值守：巡检报告和发现（详细设计 4.8）。判断全靠规则；发现的文字按查看人的语言渲染，这里只存类型和参数。
-- 兼容 H2（MySQL 模式）和 MySQL 8，时间列 DATETIME(3) 存 UTC

CREATE TABLE eh_ai_patrol_report (
    id                  BIGINT        NOT NULL PRIMARY KEY,
    started_at          DATETIME(3)   NOT NULL,
    finished_at         DATETIME(3),
    -- AUTO 定时 / MANUAL 手动
    trigger_type        VARCHAR(8)    NOT NULL,
    triggered_by        VARCHAR(64),
    -- 全部发现里最严重的级别 OK / WARN / ERROR
    level               VARCHAR(8)    NOT NULL,
    finding_count       INT           NOT NULL DEFAULT 0,
    -- 各组织的在线数 JSON：[{orgId, total, online}]，查看时按数据范围汇总
    metrics             TEXT,
    -- 讲解（覆盖全平台，只给不受限的用户看）
    narrative           TEXT,
    narrative_by_model  BOOLEAN       NOT NULL DEFAULT FALSE,
    created_at          DATETIME(3)   NOT NULL
);
CREATE INDEX idx_eh_ai_patrol_report_time ON eh_ai_patrol_report (started_at);

CREATE TABLE eh_ai_patrol_finding (
    id            BIGINT        NOT NULL PRIMARY KEY,
    report_id     BIGINT        NOT NULL,
    kind          VARCHAR(32)   NOT NULL,
    level         VARCHAR(8)    NOT NULL,
    -- DAU / ORG / FORWARD / PENDING，没有目标为空
    target_type   VARCHAR(16),
    target_id     BIGINT,
    target_name   VARCHAR(128),
    -- 所属组织，按它过滤数据范围；为空的只有不受限的用户能看
    org_id        BIGINT,
    -- 渲染文字用的参数 JSON 数组
    params        TEXT          NOT NULL,
    -- OPEN 待处理 / CONFIRMED 已确认 / IGNORED 已忽略
    status        VARCHAR(10)   NOT NULL,
    handled_by    VARCHAR(64),
    handled_at    DATETIME(3),
    remark        VARCHAR(255),
    created_at    DATETIME(3)   NOT NULL
);
CREATE INDEX idx_eh_ai_patrol_finding_report ON eh_ai_patrol_finding (report_id);
