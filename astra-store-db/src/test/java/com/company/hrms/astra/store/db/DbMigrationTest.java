package com.company.hrms.astra.store.db;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class DbMigrationTest {
    @Test
    void packagesTheBaselineSchema() throws Exception {
        try (var stream = DbMigrationTest.class.getResourceAsStream("/schema/astra-schema.sql")) {
            assertThat(stream).isNotNull();
            var sql = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            assertThat(sql.lines().filter(line -> line.startsWith("CREATE TABLE "))).hasSize(23);
            assertThat(sql.lines().filter(line -> line.startsWith("CREATE INDEX "))).hasSizeGreaterThanOrEqualTo(19);
        }
    }

    @Test
    void appliesTheCompleteInitialSchemaWithoutPhysicalConstraints() {
        try (var database = new DbTestDatabase()) {
            var jdbc = database.jdbc();
            var tables = jdbc.sql("""
                    SELECT table_name
                    FROM information_schema.tables
                    WHERE table_schema = CURRENT_SCHEMA() AND table_type = 'BASE TABLE'
                      AND LEFT(table_name, LENGTH('mock_hrms_')) <> 'mock_hrms_'
                    """).query(String.class).list();
            assertThat(tables).containsExactlyInAnyOrder("sessions", "writer_leases", "events", "registers",
                    "content_blobs", "inbox_commands", "plugin_states", "skills", "skill_revisions",
                    "declarative_tools", "declarative_tool_revisions", "agents", "agent_revisions",
                    "approval_groups", "approval_group_members", "approval_rules", "decisions_index",
                    "policy_documents", "cost_daily", "audit_logs", "shedlock", "mcp_tool_exposures", "mcp_call_audits");
            var relations = jdbc.sql("""
                    SELECT COUNT(*)
                    FROM information_schema.referential_constraints
                    WHERE constraint_schema = CURRENT_SCHEMA()
                    """).query(Integer.class).single();
            assertThat(relations).isZero();
            var indexes = jdbc.sql("""
                    SELECT indexname
                    FROM pg_indexes
                    WHERE schemaname = CURRENT_SCHEMA() AND indexname LIKE 'idx_%'
                      AND LEFT(tablename, LENGTH('mock_hrms_')) <> 'mock_hrms_'
                    """).query(String.class).list();
            assertThat(indexes).contains("idx_sessions_owner_activity", "idx_sessions_retention",
                    "idx_sessions_run_state", "idx_writer_leases_expires", "idx_events_session_type",
                    "idx_inbox_commands_accepted", "idx_approval_member_rlzy", "idx_approval_rules_priority",
                    "idx_decisions_group_status", "idx_decisions_expires", "idx_audit_logs_created",
                    "idx_mcp_audits_created", "idx_mcp_audits_actor", "idx_mcp_audits_tool");
        }
    }

    @Test
    void leavesDbaManagedSchemaUntouchedWhenDisabled() {
        try (var database = new DbTestDatabase()) {
            database.jdbc().sql("DROP TABLE mock_hrms_payslips").update();
            try (var context = database.startStoreContext(false)) {
                assertThat(context.containsBean("astraSchemaInitializer")).isFalse();
                assertThat(database.jdbc().sql("""
                        SELECT COUNT(*) FROM information_schema.tables
                        WHERE table_schema = CURRENT_SCHEMA() AND table_name = 'mock_hrms_payslips'
                        """).query(Integer.class).single()).isZero();
            }
        }
    }

    @Test
    void connectsToIsolatedBusinessSchemaInOracleCompatibilityMode() {
        try (var database = new DbTestDatabase()) {
            assertThat(database.jdbc().sql("SELECT rolsuper FROM pg_roles WHERE rolname = CURRENT_USER")
                    .query(Boolean.class).single()).isFalse();
            assertThat(database.jdbc().sql("SHOW sql_compatibility").query(String.class).single()).isEqualTo("A");
            assertThat(database.jdbc().sql("SELECT CURRENT_SCHEMA()").query(String.class).single()).startsWith("astra_it_");
        }
    }
}
