-- 平台：组织、用户、角色、权限、登录会话、登录日志、操作审计
-- 兼容 H2（MySQL 模式）和 MySQL 8；时间列存 UTC

CREATE TABLE eh_org (
    id          BIGINT       NOT NULL PRIMARY KEY,
    name        VARCHAR(64)  NOT NULL,
    code        VARCHAR(64),
    parent_id   BIGINT,
    path        VARCHAR(512) NOT NULL,
    sort        INT          NOT NULL DEFAULT 0,
    contact     VARCHAR(32),
    phone       VARCHAR(32),
    remark      VARCHAR(255),
    created_at  TIMESTAMP(3) NOT NULL,
    updated_at  TIMESTAMP(3) NOT NULL,
    version     BIGINT       NOT NULL DEFAULT 0
);
CREATE INDEX idx_eh_org_parent ON eh_org (parent_id);
CREATE INDEX idx_eh_org_path ON eh_org (path);

CREATE TABLE eh_permission (
    id          BIGINT       NOT NULL PRIMARY KEY,
    code        VARCHAR(64)  NOT NULL,
    name        VARCHAR(64)  NOT NULL,
    module      VARCHAR(32)  NOT NULL,
    sort        INT          NOT NULL DEFAULT 0,
    created_at  TIMESTAMP(3) NOT NULL,
    updated_at  TIMESTAMP(3) NOT NULL,
    version     BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT uk_eh_permission_code UNIQUE (code)
);

CREATE TABLE eh_role (
    id          BIGINT       NOT NULL PRIMARY KEY,
    code        VARCHAR(64)  NOT NULL,
    name        VARCHAR(64)  NOT NULL,
    builtin     BOOLEAN      NOT NULL DEFAULT FALSE,
    remark      VARCHAR(255),
    created_at  TIMESTAMP(3) NOT NULL,
    updated_at  TIMESTAMP(3) NOT NULL,
    version     BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT uk_eh_role_code UNIQUE (code)
);

-- 关联表只有两列复合主键，不套 BaseEntity
CREATE TABLE eh_role_permission (
    role_id         BIGINT      NOT NULL,
    permission_code VARCHAR(64) NOT NULL,
    PRIMARY KEY (role_id, permission_code)
);

CREATE TABLE eh_user (
    id                  BIGINT       NOT NULL PRIMARY KEY,
    username            VARCHAR(64)  NOT NULL,
    password_hash       VARCHAR(100) NOT NULL,
    display_name        VARCHAR(64)  NOT NULL,
    phone               VARCHAR(32),
    email               VARCHAR(128),
    org_id              BIGINT       NOT NULL,
    super_admin         BOOLEAN      NOT NULL DEFAULT FALSE,
    enabled             BOOLEAN      NOT NULL DEFAULT TRUE,
    failed_attempts     INT          NOT NULL DEFAULT 0,
    locked_until        TIMESTAMP(3),
    last_login_at       TIMESTAMP(3),
    last_login_ip       VARCHAR(64),
    password_changed_at TIMESTAMP(3),
    remark              VARCHAR(255),
    created_at          TIMESTAMP(3) NOT NULL,
    updated_at          TIMESTAMP(3) NOT NULL,
    version             BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT uk_eh_user_username UNIQUE (username)
);
CREATE INDEX idx_eh_user_org ON eh_user (org_id);

CREATE TABLE eh_user_role (
    user_id BIGINT NOT NULL,
    role_id BIGINT NOT NULL,
    PRIMARY KEY (user_id, role_id)
);
CREATE INDEX idx_eh_user_role_role ON eh_user_role (role_id);

-- 登录会话：一次登录一条，刷新令牌只存 SHA-256；轮换时保留上一个哈希用于发现令牌被盗用
CREATE TABLE eh_auth_session (
    id              BIGINT       NOT NULL PRIMARY KEY,
    user_id         BIGINT       NOT NULL,
    refresh_hash    VARCHAR(64)  NOT NULL,
    previous_hash   VARCHAR(64),
    expires_at      TIMESTAMP(3) NOT NULL,
    revoked_at      TIMESTAMP(3),
    revoke_reason   VARCHAR(64),
    ip              VARCHAR(64),
    user_agent      VARCHAR(255),
    last_used_at    TIMESTAMP(3),
    created_at      TIMESTAMP(3) NOT NULL,
    updated_at      TIMESTAMP(3) NOT NULL,
    version         BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT uk_eh_auth_session_hash UNIQUE (refresh_hash)
);
CREATE INDEX idx_eh_auth_session_user ON eh_auth_session (user_id);
CREATE INDEX idx_eh_auth_session_prev ON eh_auth_session (previous_hash);

CREATE TABLE eh_login_log (
    id          BIGINT       NOT NULL PRIMARY KEY,
    user_id     BIGINT,
    username    VARCHAR(64),
    success     BOOLEAN      NOT NULL,
    reason      VARCHAR(128),
    ip          VARCHAR(64),
    user_agent  VARCHAR(255),
    created_at  TIMESTAMP(3) NOT NULL,
    updated_at  TIMESTAMP(3) NOT NULL,
    version     BIGINT       NOT NULL DEFAULT 0
);
CREATE INDEX idx_eh_login_log_time ON eh_login_log (created_at);
CREATE INDEX idx_eh_login_log_user ON eh_login_log (username, created_at);

CREATE TABLE eh_audit_log (
    id          BIGINT       NOT NULL PRIMARY KEY,
    user_id     BIGINT,
    username    VARCHAR(64),
    module      VARCHAR(32)  NOT NULL,
    action      VARCHAR(64)  NOT NULL,
    target      VARCHAR(255),
    success     BOOLEAN      NOT NULL,
    error       VARCHAR(500),
    duration_ms BIGINT       NOT NULL DEFAULT 0,
    ip          VARCHAR(64),
    user_agent  VARCHAR(255),
    created_at  TIMESTAMP(3) NOT NULL,
    updated_at  TIMESTAMP(3) NOT NULL,
    version     BIGINT       NOT NULL DEFAULT 0
);
CREATE INDEX idx_eh_audit_log_time ON eh_audit_log (created_at);
CREATE INDEX idx_eh_audit_log_user ON eh_audit_log (user_id, created_at);

-- ---------------- 初始数据 ----------------

INSERT INTO eh_org (id, name, code, parent_id, path, sort, created_at, updated_at, version)
VALUES (1, '默认组织', 'default', NULL, '/1/', 0, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0);

-- 全部权限点：页面清单里每个页面一个查看权限，写操作单独一个。新模块的权限点也在这里登记，内置管理员自动拥有。
-- 名称是中文默认值，界面上按权限编码翻译。
INSERT INTO eh_permission (id, code, name, module, sort, created_at, updated_at, version) VALUES
(101, 'dashboard:view',     '查看首页概览',       'monitor',     101, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(102, 'monitor:view',       '查看实时数据和站点地图', 'monitor',  102, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(103, 'data:view',          '查看历史数据',       'monitor',     103, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(104, 'data:export',        '导出数据',           'monitor',     104, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(105, 'validity:view',      '查看数据完整性',     'monitor',     105, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(106, 'backfill:manage',    '下发补采',           'monitor',     106, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(107, 'alarm:view',         '查看报警',           'alarm',       107, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(108, 'alarm:handle',       '确认和关闭报警',     'alarm',       108, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(109, 'alarm-rule:manage',  '管理报警规则',       'alarm',       109, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(110, 'site:view',          '查看站点',           'ledger',      110, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(111, 'site:manage',        '管理站点',           'ledger',      111, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(112, 'dau:view',           '查看数采仪',         'ledger',      112, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(113, 'dau:manage',         '管理数采仪',         'ledger',      113, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(114, 'dau:activate',       '联网激活和未登记设备', 'ledger',    114, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(115, 'dau:key',            '管理数采仪密钥',     'ledger',      115, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(116, 'instrument:view',    '查看监测设备',       'ledger',      116, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(117, 'instrument:manage',  '管理监测设备',       'ledger',      117, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(118, 'factor:view',        '查看因子字典',       'ledger',      118, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(119, 'factor:manage',      '管理自定义因子',     'ledger',      119, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(120, 'command:view',       '查看命令记录',       'command',     120, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(121, 'command:send',       '下发命令',           'command',     121, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(122, 'raw:view',           '报文监视',           'command',     122, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(123, 'raw:capture',        '临时抓包',           'command',     123, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(124, 'tool:use',           '使用报文工具',       'command',     124, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(130, 'org:view',           '查看组织',           'system',      130, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(131, 'org:manage',         '管理组织',           'system',      131, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(132, 'user:view',          '查看用户',           'system',      132, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(133, 'user:manage',        '管理用户',           'system',      133, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(134, 'role:manage',        '管理角色',           'system',      134, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(135, 'notify:view',        '查看通知渠道',       'system',      135, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(136, 'notify:manage',      '管理通知渠道和策略', 'system',      136, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(137, 'setting:manage',     '系统设置',           'system',      137, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(138, 'audit:view',         '查看审计和登录日志', 'system',      138, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(139, 'ops:view',           '平台监控',           'system',      139, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(301, 'forward:view',       '查看 HJ 212 转发',   'integration', 301, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(302, 'forward:manage',     '管理 HJ 212 转发',   'integration', 302, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(303, 'push:view',          '查看数据推送',       'integration', 303, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(304, 'push:manage',        '管理数据推送',       'integration', 304, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(305, 'openapi:view',       '查看开放接口',       'integration', 305, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(306, 'openapi:manage',     '管理开放接口令牌',   'integration', 306, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(401, 'ai:use',             '使用 AI 助手',       'ai',          401, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(402, 'ai:manage',          '管理模型接入',       'ai',          402, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(403, 'patrol:view',        '查看运维值守',       'ai',          403, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(404, 'patrol:manage',      '管理运维值守',       'ai',          404, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(405, 'mcp:manage',         '管理 MCP 密钥',      'ai',          405, '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0);

INSERT INTO eh_role (id, code, name, builtin, remark, created_at, updated_at, version) VALUES
(1, 'admin',   '管理员', TRUE, '拥有全部权限',                 '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0),
(2, 'monitor', '监控员', TRUE, '只读：概览、监测数据、报警、台账', '2026-01-01 00:00:00', '2026-01-01 00:00:00', 0);

INSERT INTO eh_role_permission (role_id, permission_code) SELECT 1, code FROM eh_permission;

INSERT INTO eh_role_permission (role_id, permission_code) VALUES
(2, 'dashboard:view'), (2, 'monitor:view'), (2, 'data:view'), (2, 'validity:view'), (2, 'alarm:view'),
(2, 'site:view'), (2, 'dau:view'), (2, 'instrument:view'), (2, 'factor:view'), (2, 'command:view'),
(2, 'org:view'), (2, 'forward:view'), (2, 'push:view');
