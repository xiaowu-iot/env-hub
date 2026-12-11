-- AI 模型设置和调用日志（ai 模块 V300 ~ V399）。兼容 H2（MySQL 模式）和 MySQL 8；时间列 DATETIME(3) 存 UTC。

-- 模型设置：可以配多个，选一个默认。key 用平台主密钥加密（enc:v2，绑定这一行），接口只回指纹
CREATE TABLE eh_ai_model (
    id           BIGINT        NOT NULL PRIMARY KEY,
    name         VARCHAR(64)   NOT NULL,
    -- OPENAI（OpenAI 兼容接口，含 Ollama 等）/ CLAUDE
    provider     VARCHAR(16)   NOT NULL,
    base_url     VARCHAR(255),
    model        VARCHAR(128)  NOT NULL,
    api_key_enc  VARCHAR(1024),
    -- key 的 SHA-256 前 8 位（十六进制大写），页面核对用
    api_key_fp   VARCHAR(16),
    temperature  DOUBLE,
    max_tokens   INT           NOT NULL,
    timeout_sec  INT           NOT NULL,
    enabled      BOOLEAN       NOT NULL DEFAULT TRUE,
    is_default   BOOLEAN       NOT NULL DEFAULT FALSE,
    remark       VARCHAR(255),
    created_at   DATETIME(3)   NOT NULL,
    updated_at   DATETIME(3)   NOT NULL,
    version      BIGINT        NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX uk_eh_ai_model_name ON eh_ai_model (name);

-- 模型调用日志：用途、模型、耗时、token、成败。不记 key、不记提示词和回答全文
CREATE TABLE eh_ai_call_log (
    id            BIGINT        NOT NULL PRIMARY KEY,
    purpose       VARCHAR(32)   NOT NULL,
    model_id      BIGINT,
    provider      VARCHAR(16),
    model         VARCHAR(128),
    user_id       BIGINT,
    streamed      BOOLEAN       NOT NULL,
    success       BOOLEAN       NOT NULL,
    duration_ms   BIGINT        NOT NULL,
    input_tokens  INT           NOT NULL,
    output_tokens INT           NOT NULL,
    error         VARCHAR(500),
    occurred_at   DATETIME(3)   NOT NULL,
    created_at    DATETIME(3)   NOT NULL,
    updated_at    DATETIME(3)   NOT NULL,
    version       BIGINT        NOT NULL DEFAULT 0
);
CREATE INDEX idx_eh_ai_call_log_time ON eh_ai_call_log (occurred_at);

-- 工具调用日志（平台助手、MCP、运维值守、AI 辅助）：参数已打码
CREATE TABLE eh_ai_tool_log (
    id              BIGINT        NOT NULL PRIMARY KEY,
    source          VARCHAR(16)   NOT NULL,
    conversation_id BIGINT,
    user_id         BIGINT,
    username        VARCHAR(64),
    tool            VARCHAR(64)   NOT NULL,
    arguments       VARCHAR(2000),
    -- DATA / ACTION / ERROR；确认动作时 CONFIRMED / FAILED / REJECTED
    outcome         VARCHAR(16)   NOT NULL,
    summary         VARCHAR(500),
    duration_ms     BIGINT        NOT NULL,
    occurred_at     DATETIME(3)   NOT NULL,
    created_at      DATETIME(3)   NOT NULL,
    updated_at      DATETIME(3)   NOT NULL,
    version         BIGINT        NOT NULL DEFAULT 0
);
CREATE INDEX idx_eh_ai_tool_log_time ON eh_ai_tool_log (occurred_at);
