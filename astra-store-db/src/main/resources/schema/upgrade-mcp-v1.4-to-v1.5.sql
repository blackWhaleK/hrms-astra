-- 单引号包裹匿名块，确保 Spring JDBC 默认分号分隔符不会拆开块内的 DDL。
-- 多副本同时首次升级时，在审计表锁内复核列。仅历史审计使用原虚拟标识，不给新调用留默认值。
-- 工具授权不能推导为场景授权。只移除当前业务 schema 内的旧表，避免误删搜索路径中的同名表。
DO '
BEGIN
    IF EXISTS (
        SELECT 1 FROM information_schema.tables
        WHERE table_schema = CURRENT_SCHEMA() AND table_name = ''mcp_call_audits''
    ) AND NOT EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = CURRENT_SCHEMA() AND table_name = ''mcp_call_audits'' AND column_name = ''agent_id''
    ) THEN
        LOCK TABLE mcp_call_audits IN ACCESS EXCLUSIVE MODE;
        IF NOT EXISTS (
            SELECT 1 FROM information_schema.columns
            WHERE table_schema = CURRENT_SCHEMA() AND table_name = ''mcp_call_audits'' AND column_name = ''agent_id''
        ) THEN
            ALTER TABLE mcp_call_audits ADD COLUMN agent_id VARCHAR(64) DEFAULT ''astra.mcp'' NOT NULL;
            ALTER TABLE mcp_call_audits ALTER COLUMN agent_id DROP DEFAULT;
        END IF;
    END IF;
    IF EXISTS (
        SELECT 1 FROM information_schema.tables
        WHERE table_schema = CURRENT_SCHEMA() AND table_name = ''mcp_tool_exposures''
    ) THEN
        DROP TABLE IF EXISTS mcp_tool_exposures;
    END IF;
END;
';
