-- ============================================================
-- 1. 会话主表与分布式写租约（无物理外键）
-- ============================================================
CREATE TABLE IF NOT EXISTS sessions (
    session_key          VARCHAR(64)  PRIMARY KEY,
    owner_rlzy_id        VARCHAR(64)  NOT NULL,
    owner_name           VARCHAR(128) NOT NULL,
    owner_dept_id        VARCHAR(64),
    agent_id             VARCHAR(64)  NOT NULL,
    last_agent_revision  INT          NOT NULL,
    loop_id              VARCHAR(64)  NOT NULL DEFAULT 'astra.default',
    loop_version         VARCHAR(32)  NOT NULL DEFAULT '1.0.0',
    title                VARCHAR(256) NOT NULL DEFAULT '新对话',
    status               VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE',
    run_state            VARCHAR(16)  NOT NULL DEFAULT 'IDLE',
    head_seq             BIGINT       NOT NULL DEFAULT 0,
    head_digest          CHAR(64),
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_activity_at     TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_sessions_owner_activity ON sessions (owner_rlzy_id, last_activity_at DESC);
CREATE INDEX IF NOT EXISTS idx_sessions_retention      ON sessions (last_activity_at);
CREATE INDEX IF NOT EXISTS idx_sessions_run_state      ON sessions (run_state);

CREATE TABLE IF NOT EXISTS writer_leases (
    session_key VARCHAR(64)  PRIMARY KEY,
    holder_pod  VARCHAR(128) NOT NULL,
    generation  BIGINT       NOT NULL DEFAULT 1,
    acquired_at TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    expires_at  TIMESTAMPTZ  NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_writer_leases_expires ON writer_leases (expires_at);

-- ============================================================
-- 2. 核心事件账本、寄存器投影（含标量状态列）与请求留痕包
-- ============================================================
CREATE TABLE IF NOT EXISTS events (
    session_key       VARCHAR(64)  NOT NULL,
    seq               BIGINT       NOT NULL,
    type              VARCHAR(64)  NOT NULL,
    lane              VARCHAR(32)  NOT NULL DEFAULT 'main',
    origin            VARCHAR(16)  NOT NULL,
    trust             VARCHAR(16)  NOT NULL,
    register          VARCHAR(64),
    register_key      VARCHAR(128),
    source_seqs       TEXT,
    ignorable         BOOLEAN      NOT NULL DEFAULT FALSE,
    data              TEXT         NOT NULL,
    details_enc       BYTEA,
    ui_details_digest CHAR(64),
    actor             TEXT         NOT NULL,
    at                TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    integrity_mode    VARCHAR(16)  NOT NULL,
    previous_digest   CHAR(64),
    digest            CHAR(64)     NOT NULL,
    PRIMARY KEY (session_key, seq)
);
CREATE INDEX IF NOT EXISTS idx_events_session_type ON events (session_key, type, seq);

CREATE TABLE IF NOT EXISTS registers (
    session_key  VARCHAR(64)  NOT NULL,
    register     VARCHAR(64)  NOT NULL,
    register_key VARCHAR(128) NOT NULL,
    seq          BIGINT       NOT NULL,
    value        TEXT         NOT NULL,
    pending      BOOLEAN      NOT NULL DEFAULT FALSE,
    entry_kind   VARCHAR(32),
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (session_key, register, register_key)
);
CREATE INDEX IF NOT EXISTS idx_registers_session_pending ON registers (session_key, register, pending);

CREATE TABLE IF NOT EXISTS content_blobs (
    sha256_hex   CHAR(64)     PRIMARY KEY,
    kind         VARCHAR(32)  NOT NULL,
    payload      TEXT         NOT NULL,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_seen_at TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_content_blobs_seen ON content_blobs (last_seen_at);

CREATE TABLE IF NOT EXISTS inbox_commands (
    client_id    VARCHAR(64) NOT NULL,
    command_id   VARCHAR(64) NOT NULL,
    session_key  VARCHAR(64) NOT NULL,
    accepted_at  TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (client_id, command_id)
);
CREATE INDEX IF NOT EXISTS idx_inbox_commands_session  ON inbox_commands (session_key);
CREATE INDEX IF NOT EXISTS idx_inbox_commands_accepted ON inbox_commands (accepted_at);

-- ============================================================
-- 3. 插件状态、版本化 Skill、声明式 HTTP 工具与 Agent 不可变版本库
-- ============================================================
CREATE TABLE IF NOT EXISTS plugin_states (
    plugin_id   VARCHAR(64)  PRIMARY KEY,
    enabled     BOOLEAN      NOT NULL DEFAULT TRUE,
    updated_by  VARCHAR(64)  NOT NULL,
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS skills (
    skill_id        VARCHAR(64)  PRIMARY KEY,
    name            VARCHAR(128) NOT NULL,
    source_type     VARCHAR(16)  NOT NULL DEFAULT 'ADMIN',
    active_revision INT          NOT NULL DEFAULT 1,
    draft_spec      TEXT,
    enabled         BOOLEAN      NOT NULL DEFAULT TRUE,
    updated_by      VARCHAR(64)  NOT NULL,
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS skill_revisions (
    skill_id        VARCHAR(64)   NOT NULL,
    revision_no     INT           NOT NULL,
    description     VARCHAR(1024),
    markdown_body   TEXT          NOT NULL,
    activation_mode VARCHAR(16)   NOT NULL DEFAULT 'ON_DEMAND',
    content_sha256  CHAR(64)      NOT NULL,
    changelog       VARCHAR(512),
    published_by    VARCHAR(64)   NOT NULL,
    published_at    TIMESTAMPTZ   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (skill_id, revision_no)
);

CREATE TABLE IF NOT EXISTS declarative_tools (
    tool_name       VARCHAR(64)  PRIMARY KEY,
    display_name    VARCHAR(128) NOT NULL,
    active_revision INT          NOT NULL DEFAULT 1,
    draft_spec      TEXT,
    enabled         BOOLEAN      NOT NULL DEFAULT TRUE,
    updated_by      VARCHAR(64)  NOT NULL,
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS declarative_tool_revisions (
    tool_name       VARCHAR(64)  NOT NULL,
    revision_no     INT          NOT NULL,
    description     TEXT,
    input_schema    TEXT         NOT NULL,
    meta_spec       TEXT         NOT NULL,
    http_spec       TEXT         NOT NULL,
    policy_hash     CHAR(64)     NOT NULL,
    changelog       VARCHAR(512),
    published_by    VARCHAR(64)  NOT NULL,
    published_at    TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (tool_name, revision_no)
);

CREATE TABLE IF NOT EXISTS agents (
    agent_id        VARCHAR(64)  PRIMARY KEY,
    name            VARCHAR(128) NOT NULL,
    description     VARCHAR(512),
    allowed_roles   TEXT         NOT NULL,
    active_revision INT          NOT NULL DEFAULT 1,
    draft_config    TEXT,
    enabled         BOOLEAN      NOT NULL DEFAULT TRUE,
    updated_by      VARCHAR(64)  NOT NULL,
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS agent_revisions (
    agent_id               VARCHAR(64)  NOT NULL,
    revision_no            INT          NOT NULL,
    primary_model          VARCHAR(128) NOT NULL,
    fast_model             VARCHAR(128),
    compaction_model       VARCHAR(128),
    persona_prompt         TEXT         NOT NULL,
    prompt_sha256          CHAR(64)     NOT NULL,
    static_prompt_sections TEXT,
    bound_skills           TEXT         NOT NULL,
    tool_snapshots         TEXT         NOT NULL,
    toolset_fingerprint    CHAR(64)     NOT NULL,
    max_steps_per_turn     INT          NOT NULL DEFAULT 8,
    max_tokens_per_turn    INT          NOT NULL DEFAULT 32000,
    context_window         INT          NOT NULL DEFAULT 32000,
    streaming_enabled      BOOLEAN      NOT NULL DEFAULT TRUE,
    changelog              VARCHAR(512),
    published_by           VARCHAR(64)  NOT NULL,
    published_at           TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (agent_id, revision_no)
);

-- ============================================================
-- 4. 审批组、待办投影、制度文档、统计、审计与任务锁
-- ============================================================
CREATE TABLE IF NOT EXISTS approval_groups (
    group_id    VARCHAR(64)  PRIMARY KEY,
    name        VARCHAR(128) NOT NULL,
    description VARCHAR(512),
    enabled     BOOLEAN      NOT NULL DEFAULT TRUE,
    created_by  VARCHAR(64)  NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS approval_group_members (
    group_id   VARCHAR(64)  NOT NULL,
    rlzy_id    VARCHAR(64)  NOT NULL,
    user_name  VARCHAR(128) NOT NULL,
    dept_name  VARCHAR(128),
    added_by   VARCHAR(64)  NOT NULL,
    added_at   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (group_id, rlzy_id)
);
CREATE INDEX IF NOT EXISTS idx_approval_member_rlzy ON approval_group_members (rlzy_id);

CREATE TABLE IF NOT EXISTS approval_rules (
    rule_id              VARCHAR(64) PRIMARY KEY,
    priority             INT         NOT NULL DEFAULT 100,
    agent_id             VARCHAR(64),
    tool_name            VARCHAR(64),
    requester_dept_id    VARCHAR(64),
    group_id             VARCHAR(64) NOT NULL,
    expires_in_hours     INT         NOT NULL DEFAULT 24,
    forbid_self_approval BOOLEAN     NOT NULL DEFAULT TRUE,
    enabled              BOOLEAN     NOT NULL DEFAULT TRUE,
    updated_by           VARCHAR(64) NOT NULL,
    updated_at           TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_approval_rules_priority ON approval_rules (enabled, priority ASC);
CREATE INDEX IF NOT EXISTS idx_approval_rules_group    ON approval_rules (group_id);

CREATE TABLE IF NOT EXISTS decisions_index (
    decision_id          VARCHAR(64)  PRIMARY KEY,
    session_key          VARCHAR(64)  NOT NULL,
    turn_no              INT          NOT NULL,
    pinned_agent_rev     INT          NOT NULL,
    kind                 VARCHAR(32)  NOT NULL,
    group_id             VARCHAR(64)  NOT NULL,
    requester_rlzy_id    VARCHAR(64)  NOT NULL,
    requester_name       VARCHAR(128) NOT NULL,
    requester_dept_name  VARCHAR(128),
    agent_id             VARCHAR(64)  NOT NULL,
    tool_name            VARCHAR(64)  NOT NULL,
    tool_use_id          VARCHAR(64)  NOT NULL,
    summary              TEXT         NOT NULL,
    args_preview         TEXT         NOT NULL,
    forbid_self_approval BOOLEAN      NOT NULL DEFAULT TRUE,
    revision             INT          NOT NULL DEFAULT 1,
    status               VARCHAR(24)  NOT NULL,
    answered_by_rlzy_id  VARCHAR(64),
    answered_by_name     VARCHAR(128),
    answer_reason        VARCHAR(512),
    answered_at          TIMESTAMPTZ,
    expires_at           TIMESTAMPTZ  NOT NULL,
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_decisions_session      ON decisions_index (session_key);
CREATE INDEX IF NOT EXISTS idx_decisions_group_status ON decisions_index (group_id, status, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_decisions_expires      ON decisions_index (status, expires_at);

CREATE TABLE IF NOT EXISTS policy_documents (
    doc_id         VARCHAR(64)  PRIMARY KEY,
    title          VARCHAR(256) NOT NULL,
    category       VARCHAR(64)  NOT NULL,
    visibility     VARCHAR(32)  NOT NULL DEFAULT 'ALL',
    version        VARCHAR(32)  NOT NULL,
    raw_content    TEXT         NOT NULL,
    index_status   VARCHAR(24)  NOT NULL DEFAULT 'PENDING',
    chunk_count    INT          NOT NULL DEFAULT 0,
    error_message  TEXT,
    uploaded_by    VARCHAR(64)  NOT NULL,
    uploaded_at    TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at     TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS cost_daily (
    stat_date     VARCHAR(10)  NOT NULL,
    dept_id       VARCHAR(64)  NOT NULL,
    agent_id      VARCHAR(64)  NOT NULL,
    model         VARCHAR(128) NOT NULL,
    turn_count    BIGINT       NOT NULL DEFAULT 0,
    input_tokens  BIGINT       NOT NULL DEFAULT 0,
    output_tokens BIGINT       NOT NULL DEFAULT 0,
    PRIMARY KEY (stat_date, dept_id, agent_id, model)
);

CREATE TABLE IF NOT EXISTS audit_logs (
    id            BIGSERIAL    PRIMARY KEY,
    actor_rlzy_id VARCHAR(64)  NOT NULL,
    action        VARCHAR(64)  NOT NULL,
    target_type   VARCHAR(64)  NOT NULL,
    target_id     VARCHAR(128) NOT NULL,
    detail        TEXT         NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_audit_logs_created ON audit_logs (created_at DESC);

CREATE TABLE IF NOT EXISTS shedlock (
    name       VARCHAR(64)  PRIMARY KEY,
    lock_until TIMESTAMPTZ  NOT NULL,
    locked_at  TIMESTAMPTZ  NOT NULL,
    locked_by  VARCHAR(255) NOT NULL
);

-- 5. 受控 MCP Server 场景暴露开关与调用审计（v1.5，无物理外键）
-- ============================================================
CREATE TABLE IF NOT EXISTS mcp_scene_exposures (
    agent_id   VARCHAR(64)  PRIMARY KEY,
    enabled    BOOLEAN      NOT NULL DEFAULT FALSE,
    updated_by VARCHAR(64)  NOT NULL,
    updated_at TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS mcp_call_audits (
    id          BIGSERIAL    PRIMARY KEY,
    trace_id    VARCHAR(64)  NOT NULL,
    agent_id    VARCHAR(64)  NOT NULL,
    rlzy_id     VARCHAR(64)  NOT NULL,
    dept_id     VARCHAR(64),
    tool_name   VARCHAR(64)  NOT NULL,
    read_only   BOOLEAN      NOT NULL,
    outcome     VARCHAR(32)  NOT NULL,                           -- SUCCESS | REJECTED | PARKED | FAILED
    error_code  VARCHAR(64),
    session_key VARCHAR(64),                                     -- 写操作进入账本会话时记录关联 session_key
    decision_id VARCHAR(64),                                     -- 触发审批挂起时记录关联 decision_id
    duration_ms BIGINT       NOT NULL DEFAULT 0,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_mcp_audits_created ON mcp_call_audits (created_at DESC);
CREATE INDEX IF NOT EXISTS idx_mcp_audits_agent   ON mcp_call_audits (agent_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_mcp_audits_actor   ON mcp_call_audits (rlzy_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_mcp_audits_tool    ON mcp_call_audits (tool_name, created_at DESC);
