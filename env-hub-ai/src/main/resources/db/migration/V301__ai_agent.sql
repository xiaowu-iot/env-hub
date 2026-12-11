-- 平台助手：会话、消息、待确认动作。时间列 DATETIME(3) 存 UTC。

CREATE TABLE eh_ai_conversation (
    id             BIGINT        NOT NULL PRIMARY KEY,
    user_id        BIGINT        NOT NULL,
    title          VARCHAR(128)  NOT NULL,
    message_count  INT           NOT NULL,
    input_tokens   BIGINT        NOT NULL,
    output_tokens  BIGINT        NOT NULL,
    last_active_at DATETIME(3)   NOT NULL,
    created_at     DATETIME(3)   NOT NULL,
    updated_at     DATETIME(3)   NOT NULL,
    version        BIGINT        NOT NULL DEFAULT 0
);
CREATE INDEX idx_eh_ai_conversation_user ON eh_ai_conversation (user_id, last_active_at);

-- 会话里的消息：USER / ASSISTANT / TOOL。用户消息存打码后的原话；助手消息带工具调用和模型原样返回的内容
CREATE TABLE eh_ai_message (
    id              BIGINT        NOT NULL PRIMARY KEY,
    conversation_id BIGINT        NOT NULL,
    seq             INT           NOT NULL,
    role            VARCHAR(16)   NOT NULL,
    content         TEXT,
    context_note    VARCHAR(255),
    tool_calls      TEXT,
    tool_call_id    VARCHAR(128),
    tool_name       VARCHAR(64),
    is_error        BOOLEAN       NOT NULL DEFAULT FALSE,
    native_protocol VARCHAR(16),
    native_content  TEXT,
    action_id       BIGINT,
    created_at      DATETIME(3)   NOT NULL,
    updated_at      DATETIME(3)   NOT NULL,
    version         BIGINT        NOT NULL DEFAULT 0
);
CREATE INDEX idx_eh_ai_message_conv ON eh_ai_message (conversation_id, seq);

-- 待确认动作：AI 发起的写操作一律先落这里，人确认后才执行
CREATE TABLE eh_ai_pending_action (
    id              BIGINT        NOT NULL PRIMARY KEY,
    tool            VARCHAR(64)   NOT NULL,
    title           VARCHAR(255)  NOT NULL,
    detail          TEXT,
    payload         TEXT          NOT NULL,
    permission      VARCHAR(64)   NOT NULL,
    -- PENDING / EXECUTING / SUCCEEDED / FAILED / REJECTED / EXPIRED
    status          VARCHAR(16)   NOT NULL,
    -- AGENT / MCP / PATROL / ASSIST
    source          VARCHAR(16)   NOT NULL,
    user_id         BIGINT,
    username        VARCHAR(64),
    conversation_id BIGINT,
    ref_key         VARCHAR(128),
    expires_at      DATETIME(3)   NOT NULL,
    decided_by      VARCHAR(64),
    decided_at      DATETIME(3),
    success         BOOLEAN,
    result          TEXT,
    created_at      DATETIME(3)   NOT NULL,
    updated_at      DATETIME(3)   NOT NULL,
    version         BIGINT        NOT NULL DEFAULT 0
);
CREATE INDEX idx_eh_ai_action_status ON eh_ai_pending_action (status, expires_at);
CREATE INDEX idx_eh_ai_action_ref ON eh_ai_pending_action (ref_key);
CREATE INDEX idx_eh_ai_action_user ON eh_ai_pending_action (user_id);
