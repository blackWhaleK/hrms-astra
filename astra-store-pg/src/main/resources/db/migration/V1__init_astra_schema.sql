-- ============================================================
-- 1. 会话主表与分布式写租约
-- ============================================================
CREATE TABLE sessions (
    session_key          VARCHAR(64)  PRIMARY KEY,
    owner_rlzy_id        VARCHAR(64)  NOT NULL,
    owner_name           VARCHAR(128) NOT NULL,
    owner_dept_id        VARCHAR(64),
    agent_id             VARCHAR(64)  NOT NULL,
    last_agent_revision  INT          NOT NULL,                  -- 最近一次回合使用的 Agent 版本号
    loop_id              VARCHAR(64)  NOT NULL DEFAULT 'astra.default',
    loop_version         VARCHAR(32)  NOT NULL DEFAULT '1.0.0',
    title                VARCHAR(256) NOT NULL DEFAULT '新对话',
    status               VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE', -- ACTIVE | CLOSED | FAULTED
    run_state            VARCHAR(16)  NOT NULL DEFAULT 'IDLE',   -- IDLE | RUNNING | PARKED
    head_seq             BIGINT       NOT NULL DEFAULT 0,
    head_digest          CHAR(64),
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    last_activity_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_sessions_owner_activity ON sessions (owner_rlzy_id, last_activity_at DESC);
CREATE INDEX idx_sessions_retention      ON sessions (last_activity_at);
CREATE INDEX idx_sessions_run_state      ON sessions (run_state) WHERE run_state IN ('RUNNING', 'PARKED');

CREATE TABLE writer_leases (
    session_key VARCHAR(64)  PRIMARY KEY REFERENCES sessions(session_key) ON DELETE CASCADE,
    holder_pod  VARCHAR(128) NOT NULL,
    generation  BIGINT       NOT NULL DEFAULT 1,
    acquired_at TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    expires_at  TIMESTAMPTZ  NOT NULL
);
CREATE INDEX idx_writer_leases_expires ON writer_leases (expires_at);

-- ============================================================
-- 2. 核心事件账本、寄存器投影（含 op.state / inbox / decision）与请求留痕包
-- ============================================================
CREATE TABLE events (
    session_key       VARCHAR(64)  NOT NULL REFERENCES sessions(session_key) ON DELETE CASCADE,
    seq               BIGINT       NOT NULL,
    type              VARCHAR(64)  NOT NULL,
    lane              VARCHAR(32)  NOT NULL DEFAULT 'main',
    origin            VARCHAR(16)  NOT NULL,
    trust             VARCHAR(16)  NOT NULL,
    register          VARCHAR(64),
    register_key      VARCHAR(128),
    source_seqs       BIGINT[],
    ignorable         BOOLEAN      NOT NULL DEFAULT FALSE,
    data              JSONB        NOT NULL,
    details_enc       BYTEA,
    ui_details_digest CHAR(64),
    actor             JSONB        NOT NULL,
    at                TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    integrity_mode    VARCHAR(16)  NOT NULL, -- ANCHOR | CHAIN
    previous_digest   CHAR(64),
    digest            CHAR(64)     NOT NULL,
    PRIMARY KEY (session_key, seq)
);
CREATE INDEX idx_events_session_type ON events (session_key, type, seq);

CREATE TABLE registers (
    session_key  VARCHAR(64)  NOT NULL REFERENCES sessions(session_key) ON DELETE CASCADE,
    register     VARCHAR(64)  NOT NULL, -- op.state | inbox | decision/state | budget.state | plan.items
    register_key VARCHAR(128) NOT NULL,
    seq          BIGINT       NOT NULL,
    value        JSONB        NOT NULL,
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    PRIMARY KEY (session_key, register, register_key)
);

-- 内容寻址去重表：保存每次模型调用实际渲染的提示词分段与工具 Schema 快照，供 Trace 审计与 Diff
CREATE TABLE content_blobs (
    sha256_hex   CHAR(64)     PRIMARY KEY,
    kind         VARCHAR(32)  NOT NULL, -- PROMPT_SECTIONS | TOOL_SCHEMAS
    payload      JSONB        NOT NULL,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    last_seen_at TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TABLE inbox_commands (
    client_id    VARCHAR(64) NOT NULL,
    command_id   VARCHAR(64) NOT NULL,
    session_key  VARCHAR(64) NOT NULL REFERENCES sessions(session_key) ON DELETE CASCADE,
    accepted_at  TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (client_id, command_id)
);
CREATE INDEX idx_inbox_commands_accepted ON inbox_commands (accepted_at);

-- ============================================================
-- 3. 插件状态、版本化 Skill、声明式 HTTP 工具与 Agent 不可变版本库
-- ============================================================
CREATE TABLE plugin_states (
    plugin_id   VARCHAR(64)  PRIMARY KEY,
    enabled     BOOLEAN      NOT NULL DEFAULT TRUE,
    updated_by  VARCHAR(64)  NOT NULL,
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TABLE skills (
    skill_id        VARCHAR(64)  PRIMARY KEY,
    name            VARCHAR(128) NOT NULL,
    source_type     VARCHAR(16)  NOT NULL DEFAULT 'ADMIN', -- BUILTIN | ADMIN
    active_revision INT          NOT NULL DEFAULT 1,
    draft_spec      JSONB,                                 -- 未发布草稿：{description, markdownBody, activationMode}
    enabled         BOOLEAN      NOT NULL DEFAULT TRUE,
    updated_by      VARCHAR(64)  NOT NULL,
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TABLE skill_revisions (
    skill_id        VARCHAR(64)  NOT NULL REFERENCES skills(skill_id) ON DELETE CASCADE,
    revision_no     INT          NOT NULL,
    description     VARCHAR(1024) NOT NULL,
    markdown_body   TEXT         NOT NULL,
    activation_mode VARCHAR(16)  NOT NULL DEFAULT 'ON_DEMAND', -- ALWAYS | ON_DEMAND
    content_sha256  CHAR(64)     NOT NULL,
    changelog       VARCHAR(512),
    published_by    VARCHAR(64)  NOT NULL,
    published_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    PRIMARY KEY (skill_id, revision_no)
);

CREATE TABLE declarative_tools (
    tool_name       VARCHAR(64)  PRIMARY KEY,              -- 强制前缀 ext_hr_
    display_name    VARCHAR(128) NOT NULL,
    active_revision INT          NOT NULL DEFAULT 1,
    draft_spec      JSONB,                                 -- 草稿配置
    enabled         BOOLEAN      NOT NULL DEFAULT TRUE,
    updated_by      VARCHAR(64)  NOT NULL,
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TABLE declarative_tool_revisions (
    tool_name       VARCHAR(64)  NOT NULL REFERENCES declarative_tools(tool_name) ON DELETE CASCADE,
    revision_no     INT          NOT NULL,
    description     TEXT         NOT NULL,
    input_schema    JSONB        NOT NULL,
    meta_spec       JSONB        NOT NULL,                 -- {readOnly, destructive, outward, replay, sensitivity, requiredRoles}
    http_spec       JSONB        NOT NULL,                 -- {method, pathTemplate, queryMap, bodyTemplate, responseJsonPath, maskFields, summaryTemplate}
    policy_hash     CHAR(64)     NOT NULL,
    changelog       VARCHAR(512),
    published_by    VARCHAR(64)  NOT NULL,
    published_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    PRIMARY KEY (tool_name, revision_no)
);

CREATE TABLE agents (
    agent_id        VARCHAR(64)  PRIMARY KEY,
    name            VARCHAR(128) NOT NULL,
    description     VARCHAR(512),
    allowed_roles   TEXT[]       NOT NULL,
    active_revision INT          NOT NULL DEFAULT 1,       -- 新回合默认采用的版本指针（回滚只需改此指针）
    draft_config    JSONB,                                 -- 管理员编辑中的未发布草稿
    enabled         BOOLEAN      NOT NULL DEFAULT TRUE,
    updated_by      VARCHAR(64)  NOT NULL,
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TABLE agent_revisions (
    agent_id            VARCHAR(64)  NOT NULL REFERENCES agents(agent_id) ON DELETE CASCADE,
    revision_no         INT          NOT NULL,
    primary_model       VARCHAR(128) NOT NULL,
    fast_model          VARCHAR(128),
    compaction_model    VARCHAR(128),
    persona_prompt      TEXT         NOT NULL,             -- 锁定的角色与规则提示词正文
    prompt_sha256       CHAR(64)     NOT NULL,
    bound_skills        JSONB        NOT NULL,             -- [{skillId, revisionNo, activationMode}]
    tool_snapshots      JSONB        NOT NULL,             -- 冻结的可调用工具完整清单(含 name, source, rev, schema, meta, policyHash, deferLoading)
    toolset_fingerprint CHAR(64)     NOT NULL,
    max_steps_per_turn  INT          NOT NULL DEFAULT 8,
    max_tokens_per_turn INT          NOT NULL DEFAULT 32000,
    context_window      INT          NOT NULL DEFAULT 32000,
    streaming_enabled   BOOLEAN      NOT NULL DEFAULT TRUE,
    changelog           VARCHAR(512) NOT NULL,
    published_by        VARCHAR(64)  NOT NULL,
    published_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    PRIMARY KEY (agent_id, revision_no)
);

-- ============================================================
-- 4. 审批组、待办投影、制度文档、统计、审计与任务锁
-- ============================================================
CREATE TABLE approval_groups (
    group_id    VARCHAR(64)  PRIMARY KEY,
    name        VARCHAR(128) NOT NULL,
    description VARCHAR(512),
    enabled     BOOLEAN      NOT NULL DEFAULT TRUE,
    created_by  VARCHAR(64)  NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TABLE approval_group_members (
    group_id   VARCHAR(64)  NOT NULL REFERENCES approval_groups(group_id) ON DELETE CASCADE,
    rlzy_id    VARCHAR(64)  NOT NULL,
    user_name  VARCHAR(128) NOT NULL,
    dept_name  VARCHAR(128),
    added_by   VARCHAR(64)  NOT NULL,
    added_at   TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    PRIMARY KEY (group_id, rlzy_id)
);
CREATE INDEX idx_approval_member_rlzy ON approval_group_members (rlzy_id);

CREATE TABLE approval_rules (
    rule_id              VARCHAR(64) PRIMARY KEY,
    priority             INT         NOT NULL DEFAULT 100,
    agent_id             VARCHAR(64),
    tool_name            VARCHAR(64),
    requester_dept_id    VARCHAR(64),
    group_id             VARCHAR(64) NOT NULL REFERENCES approval_groups(group_id),
    expires_in_hours     INT         NOT NULL DEFAULT 24,
    forbid_self_approval BOOLEAN     NOT NULL DEFAULT TRUE,
    enabled              BOOLEAN     NOT NULL DEFAULT TRUE,
    updated_by           VARCHAR(64) NOT NULL,
    updated_at           TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_approval_rules_priority ON approval_rules (enabled, priority ASC);

CREATE TABLE decisions_index (
    decision_id          VARCHAR(64)  PRIMARY KEY,
    session_key          VARCHAR(64)  NOT NULL REFERENCES sessions(session_key) ON DELETE CASCADE,
    turn_no              INT          NOT NULL,
    pinned_agent_rev     INT          NOT NULL,
    kind                 VARCHAR(32)  NOT NULL, -- TOOL_APPROVAL | UNKNOWN_OUTCOME
    group_id             VARCHAR(64)  NOT NULL,
    requester_rlzy_id    VARCHAR(64)  NOT NULL,
    requester_name       VARCHAR(128) NOT NULL,
    requester_dept_name  VARCHAR(128),
    agent_id             VARCHAR(64)  NOT NULL,
    tool_name            VARCHAR(64)  NOT NULL,
    tool_use_id          VARCHAR(64)  NOT NULL,
    summary              TEXT         NOT NULL,
    args_preview         JSONB        NOT NULL,
    forbid_self_approval BOOLEAN      NOT NULL DEFAULT TRUE,
    revision             INT          NOT NULL DEFAULT 1,
    status               VARCHAR(24)  NOT NULL, -- PENDING | APPROVED | REJECTED | EXPIRED | CONSUMED
    answered_by_rlzy_id  VARCHAR(64),
    answered_by_name     VARCHAR(128),
    answer_reason        VARCHAR(512),
    answered_at          TIMESTAMPTZ,
    expires_at           TIMESTAMPTZ  NOT NULL,
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_decisions_group_status ON decisions_index (group_id, status, created_at DESC);
CREATE INDEX idx_decisions_expires      ON decisions_index (status, expires_at) WHERE status = 'PENDING';

CREATE TABLE policy_documents (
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
    uploaded_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TABLE cost_daily (
    stat_date     DATE         NOT NULL,
    dept_id       VARCHAR(64)  NOT NULL,
    agent_id      VARCHAR(64)  NOT NULL,
    model         VARCHAR(128) NOT NULL,
    turn_count    BIGINT       NOT NULL DEFAULT 0,
    input_tokens  BIGINT       NOT NULL DEFAULT 0,
    output_tokens BIGINT       NOT NULL DEFAULT 0,
    PRIMARY KEY (stat_date, dept_id, agent_id, model)
);

CREATE TABLE audit_logs (
    id            BIGSERIAL    PRIMARY KEY,
    actor_rlzy_id VARCHAR(64)  NOT NULL,
    action        VARCHAR(64)  NOT NULL,
    target_type   VARCHAR(64)  NOT NULL,
    target_id     VARCHAR(128) NOT NULL,
    detail        JSONB        NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_audit_logs_created ON audit_logs (created_at DESC);

CREATE TABLE shedlock (
    name       VARCHAR(64)  PRIMARY KEY,
    lock_until TIMESTAMPTZ  NOT NULL,
    locked_at  TIMESTAMPTZ  NOT NULL,
    locked_by  VARCHAR(255) NOT NULL
);
