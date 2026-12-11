-- MCP 访问密钥：只存 SHA-256 哈希，明文只在创建时返回一次。时间列 DATETIME(3) 存 UTC。
CREATE TABLE eh_ai_mcp_key (
    id           BIGINT        NOT NULL PRIMARY KEY,
    name         VARCHAR(64)   NOT NULL,
    key_prefix   VARCHAR(16)   NOT NULL,
    key_hash     VARCHAR(64)   NOT NULL,
    -- 数据范围：这个组织及下级；空表示全部（只有超级管理员能建）
    org_id       BIGINT,
    allow_write  BOOLEAN       NOT NULL DEFAULT FALSE,
    -- 创建人：工具按他的权限点执行，写工具生成的待确认动作归他确认
    user_id      BIGINT        NOT NULL,
    created_by   VARCHAR(64),
    expires_at   DATETIME(3),
    last_used_at DATETIME(3),
    created_at   DATETIME(3)   NOT NULL,
    updated_at   DATETIME(3)   NOT NULL,
    version      BIGINT        NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX uk_eh_ai_mcp_key_hash ON eh_ai_mcp_key (key_hash);
CREATE INDEX idx_eh_ai_mcp_key_org ON eh_ai_mcp_key (org_id);
