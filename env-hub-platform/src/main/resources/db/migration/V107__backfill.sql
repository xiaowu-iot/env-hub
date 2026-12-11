-- 补采任务：按数采仪串行下发 2051 / 2061 / 2031 提取历史数据，结果按命令的最终状态落到任务上
-- 兼容 H2（MySQL 模式）和 MySQL 8，时间列存 UTC

CREATE TABLE eh_backfill_task (
    id           BIGINT         NOT NULL PRIMARY KEY,
    dau_id       BIGINT         NOT NULL,
    site_id      BIGINT,
    -- MINUTE / HOUR / DAY
    period       VARCHAR(8)     NOT NULL,
    -- 要提取的时段（时段开始时间，含两端）
    begin_time   DATETIME(3)    NOT NULL,
    end_time     DATETIME(3)    NOT NULL,
    -- QUEUED / RUNNING / SUCCESS / NO_DATA / FAILED / TIMEOUT / CANCELLED
    status       VARCHAR(16)    NOT NULL,
    command_id   BIGINT,
    attempts     INT            NOT NULL DEFAULT 0,
    data_count   INT            NOT NULL DEFAULT 0,
    -- MANUAL 页面点选 / AUTO 自动补采
    source       VARCHAR(8)     NOT NULL,
    created_by   VARCHAR(64),
    created_at   DATETIME(3)    NOT NULL,
    started_at   DATETIME(3),
    finished_at  DATETIME(3),
    error        VARCHAR(500)
);
CREATE INDEX idx_eh_backfill_dau ON eh_backfill_task (dau_id, status);
CREATE INDEX idx_eh_backfill_status ON eh_backfill_task (status, created_at);
CREATE INDEX idx_eh_backfill_site ON eh_backfill_task (site_id, created_at);
