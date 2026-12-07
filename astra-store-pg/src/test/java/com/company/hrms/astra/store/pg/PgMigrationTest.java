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
                    WHERE table_schema = CURRENT_SCHEMA() AND table_type = 'BASE TABLE'
                      AND table_name <> 'flyway_schema_history'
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
    @Test
    void backfillsShanghaiUsageOnceAndSkipsApprovalResumption() {
        try (var database = new PgTestDatabase(jdbc -> {
            jdbc.sql("""
                    INSERT INTO sessions (session_key, owner_rlzy_id, owner_name, owner_dept_id, agent_id, last_agent_revision)
                    VALUES ('history', 'RL000009', '测试员工', 'dept', 'agent', 1)
                    """).update();
            jdbc.sql("""
                    INSERT INTO agents (agent_id, name, allowed_roles, updated_by)
                    VALUES ('agent', '测试助手', ARRAY['EMPLOYEE'], 'system')
                    """).update();
            jdbc.sql("""
                    INSERT INTO agent_revisions (agent_id, revision_no, primary_model, persona_prompt, prompt_sha256,
                                                 bound_skills, tool_snapshots, toolset_fingerprint, changelog, published_by)
                    VALUES ('agent', 1, 'fixture', '测试', REPEAT('a', 64), '[]', '[]', REPEAT('b', 64), '测试', 'system')
                    """).update();
            jdbc.sql("""
                    INSERT INTO events (session_key, seq, type, origin, trust, data, actor, at, integrity_mode, digest) VALUES
                    ('history', 1, 'turn/start', 'SYSTEM', 'TRUSTED', '{"agentRevision":1,"trigger":"user-prompt"}',
                        '{}', '2026-12-06T16:00:00Z', 'CHAIN', REPEAT('c', 64)),
                    ('history', 2, 'turn/start', 'SYSTEM', 'TRUSTED', '{"agentRevision":1,"trigger":"approval-resume"}',
                        '{}', '2026-12-06T17:00:00Z', 'CHAIN', REPEAT('d', 64)),
                    ('history', 3, 'cost/ledger', 'SYSTEM', 'TRUSTED', '{"model":"fixture","inputTokens":32,"outputTokens":7}',
                        '{}', '2026-12-06T17:01:00Z', 'CHAIN', REPEAT('e', 64))
                    """).update();
        })) {
            assertBackfilledUsage(database);
            try (var first = database.startStoreContext(); var second = database.startStoreContext()) {
                assertThat(first.isActive()).isTrue();
                assertThat(second.isActive()).isTrue();
                var one = java.util.concurrent.CompletableFuture.supplyAsync(() -> database.flyway().migrate());
                var two = java.util.concurrent.CompletableFuture.supplyAsync(() -> database.flyway().migrate());
                assertThat(one.join().migrationsExecuted + two.join().migrationsExecuted).isZero();
            }
            assertBackfilledUsage(database);
        }
    }

    private static void assertBackfilledUsage(PgTestDatabase database) {
        assertThat(database.jdbc().sql("""
                SELECT CONCAT(stat_date, ':', dept_id, ':', model, ':', turn_count, ':', input_tokens, ':', output_tokens)
                FROM cost_daily
                """).query(String.class).list()).containsExactly("2026-12-07:dept:fixture:1:32:7");
    }

}
