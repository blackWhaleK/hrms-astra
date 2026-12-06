package com.company.hrms.astra.store.pg;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class PgMigrationTest {
    @Test
    void packagesTheVersionedMigrationAsAnOrdinaryJarResource() throws Exception {
        try (var stream = PgMigrationTest.class.getResourceAsStream("/db/migration/V1__init_astra_schema.sql")) {
            assertThat(stream).isNotNull();
            var sql = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            assertThat(sql.lines().filter(line -> line.startsWith("CREATE TABLE "))).hasSize(21);
            assertThat(sql.lines().filter(line -> line.startsWith("CREATE INDEX "))).hasSize(11);
        }
    }

    @Test
    void appliesTheCompleteInitialSchemaAndCanRerunFlyway() {
        try (var database = new PgTestDatabase()) {
            var jdbc = database.jdbc();
            var tables = jdbc.sql("""
                    SELECT table_name
                    FROM information_schema.tables
                    WHERE table_schema = CURRENT_SCHEMA() AND table_name <> 'flyway_schema_history'
                      AND LEFT(table_name, LENGTH('mock_hrms_')) <> 'mock_hrms_'
                    """).query(String.class).list();
            assertThat(tables).containsExactlyInAnyOrder("sessions", "writer_leases", "events", "registers",
                    "content_blobs", "inbox_commands", "plugin_states", "skills", "skill_revisions",
                    "declarative_tools", "declarative_tool_revisions", "agents", "agent_revisions",
                    "approval_groups", "approval_group_members", "approval_rules", "decisions_index",
                    "policy_documents", "cost_daily", "audit_logs", "shedlock");
            var cascades = jdbc.sql("""
                    SELECT COUNT(*)
                    FROM information_schema.referential_constraints
                    WHERE constraint_schema = CURRENT_SCHEMA() AND delete_rule = 'CASCADE'
                    """).query(Integer.class).single();
            assertThat(cascades).isEqualTo(9);
            var indexes = jdbc.sql("""
                    SELECT indexname
                    FROM pg_indexes
                    WHERE schemaname = CURRENT_SCHEMA() AND indexname LIKE 'idx_%'
                      AND LEFT(tablename, LENGTH('mock_hrms_')) <> 'mock_hrms_'
                    """).query(String.class).list();
            assertThat(indexes).containsExactlyInAnyOrder("idx_sessions_owner_activity", "idx_sessions_retention",
                    "idx_sessions_run_state", "idx_writer_leases_expires", "idx_events_session_type",
                    "idx_inbox_commands_accepted", "idx_approval_member_rlzy", "idx_approval_rules_priority",
                    "idx_decisions_group_status", "idx_decisions_expires", "idx_audit_logs_created");
            assertThat(database.flyway().migrate().migrationsExecuted).isZero();
            database.flyway().validate();
        }
    }
}
