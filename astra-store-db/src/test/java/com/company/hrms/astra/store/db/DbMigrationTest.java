package com.company.hrms.astra.store.db;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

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
                    "policy_documents", "cost_daily", "audit_logs", "shedlock", "mcp_scene_exposures", "mcp_call_audits");
            assertThat(jdbc.sql("""
                    SELECT table_name FROM information_schema.columns
                    WHERE table_schema = CURRENT_SCHEMA() AND column_name = 'agent_id'
                      AND table_name IN ('mcp_scene_exposures', 'mcp_call_audits')
                      AND is_nullable = 'NO' AND character_maximum_length = 64
                    """).query(String.class).list()).containsExactlyInAnyOrder("mcp_scene_exposures", "mcp_call_audits");
            jdbc.sql("INSERT INTO mcp_scene_exposures(agent_id, updated_by) VALUES ('hr-self-service', 'admin')").update();
            assertThat(jdbc.sql("SELECT enabled FROM mcp_scene_exposures").query(Boolean.class).single()).isFalse();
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
                    "idx_mcp_audits_created", "idx_mcp_audits_agent", "idx_mcp_audits_actor", "idx_mcp_audits_tool");
        }
    }

    @Test
    void startupUpgradesLegacyAuditsBeforeCreatingTheSceneIndex() {
        try (var database = new DbTestDatabase()) {
            var jdbc = database.jdbc();
            restoreLegacySchema(jdbc);
            try (var context = database.startStoreContext(true)) {
                assertThat(context.containsBean("astraSchemaInitializer")).isTrue();
                assertUpgraded(jdbc);
                assertThat(jdbc.sql("SELECT COUNT(*) FROM mcp_scene_exposures").query(Integer.class).single()).isZero();
                assertThat(jdbc.sql("""
                        SELECT COUNT(*) FROM pg_indexes
                        WHERE schemaname = CURRENT_SCHEMA() AND indexname = 'idx_mcp_audits_agent'
                        """).query(Integer.class).single()).isOne();
            }
        }
    }

    @Test
    void upgradeScriptCanRunTwiceWithoutReassigningExistingAudits() {
        try (var database = new DbTestDatabase()) {
            var jdbc = database.jdbc();
            restoreLegacySchema(jdbc);
            var upgrade = new ResourceDatabasePopulator(new ClassPathResource("schema/upgrade-mcp-v1.4-to-v1.5.sql"));
            upgrade.execute(database.dataSource());
            assertUpgraded(jdbc);
            jdbc.sql("""
                    INSERT INTO mcp_call_audits(trace_id, agent_id, rlzy_id, tool_name, read_only, outcome)
                    VALUES ('new-call', 'hr-self-service', 'actor', 'hr_my_profile', TRUE, 'SUCCESS')
                    """).update();
            upgrade.execute(database.dataSource());
            assertUpgraded(jdbc);
            assertThat(jdbc.sql("SELECT agent_id FROM mcp_call_audits WHERE trace_id = 'new-call'")
                    .query(String.class).single()).isEqualTo("hr-self-service");
        }
    }

    @Test
    void leavesDbaManagedSchemaUntouchedWhenDisabled() {
        try (var database = new DbTestDatabase()) {
            var jdbc = database.jdbc();
            restoreLegacySchema(jdbc);
            jdbc.sql("DROP TABLE mock_hrms_payslips").update();
            try (var context = database.startStoreContext(false)) {
                assertThat(context.containsBean("astraSchemaInitializer")).isFalse();
                assertThat(jdbc.sql("SELECT enabled FROM mcp_tool_exposures").query(Boolean.class).single()).isTrue();
                assertThat(jdbc.sql("""
                        SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = CURRENT_SCHEMA()
                        AND table_name = 'mcp_call_audits' AND column_name = 'agent_id'
                        """).query(Integer.class).single()).isZero();
                assertThat(jdbc.sql("""
                        SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = CURRENT_SCHEMA()
                        AND table_name IN ('mock_hrms_payslips', 'mcp_scene_exposures')
                        """).query(Integer.class).single()).isZero();
            }
        }
    }

    private static void restoreLegacySchema(JdbcClient jdbc) {
        jdbc.sql("DROP INDEX idx_mcp_audits_agent").update();
        jdbc.sql("ALTER TABLE mcp_call_audits DROP COLUMN agent_id").update();
        jdbc.sql("ALTER TABLE mcp_scene_exposures RENAME TO mcp_tool_exposures").update();
        jdbc.sql("ALTER TABLE mcp_tool_exposures RENAME COLUMN agent_id TO tool_name").update();
        jdbc.sql("""
                INSERT INTO mcp_tool_exposures(tool_name, enabled, updated_by)
                VALUES ('hr_my_profile', TRUE, 'admin')
                """).update();
        jdbc.sql("""
                INSERT INTO mcp_call_audits(trace_id, rlzy_id, tool_name, read_only, outcome)
                VALUES ('legacy', 'actor', 'hr_my_profile', TRUE, 'SUCCESS')
                """).update();
    }

    private static void assertUpgraded(JdbcClient jdbc) {
        assertThat(jdbc.sql("SELECT agent_id FROM mcp_call_audits WHERE trace_id = 'legacy'")
                .query(String.class).single()).isEqualTo("astra.mcp");
        assertThat(jdbc.sql("""
                SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = CURRENT_SCHEMA()
                AND table_name = 'mcp_call_audits' AND column_name = 'agent_id'
                AND column_default IS NULL AND is_nullable = 'NO' AND character_maximum_length = 64
                """).query(Integer.class).single()).isOne();
        assertThat(jdbc.sql("""
                SELECT COUNT(*) FROM information_schema.tables
                WHERE table_schema = CURRENT_SCHEMA() AND table_name = 'mcp_tool_exposures'
                """).query(Integer.class).single()).isZero();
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
