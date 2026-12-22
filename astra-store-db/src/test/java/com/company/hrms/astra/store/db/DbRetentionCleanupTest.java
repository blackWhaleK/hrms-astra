package com.company.hrms.astra.store.db;

import com.company.hrms.astra.store.db.mapper.RetentionMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.OffsetDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class DbRetentionCleanupTest {
    private static final OffsetDateTime OLD = OffsetDateTime.parse("2020-01-01T00:00:00Z");
    private static final OffsetDateTime RECENT = OffsetDateTime.parse("2090-01-01T00:00:00Z");
    private static final String PROMPT = "a".repeat(64);
    private static final String TOOLS = "b".repeat(64);
    private static final String EXPIRED = "c".repeat(64);
    private static final String FRESH = "d".repeat(64);

    @Test
    @Timeout(30)
    void purgesOnlySettledSessionsAndUnreferencedBlobsInMultipleBatches() {
        try (var database = new DbTestDatabase(); var store = database.startStoreContext()) {
            var jdbc = database.jdbc();
            seedSessions(jdbc);
            seedAuditAndPermanentRows(jdbc);
            jdbc.sql("""
                    INSERT INTO mcp_call_audits(trace_id, agent_id, rlzy_id, tool_name, read_only, outcome, created_at)
                    SELECT target_id, 'hr-self-service', actor_rlzy_id, 'hr_my_profile', TRUE, 'SUCCESS', created_at FROM audit_logs
                    """).update();
            jdbc.sql("""
                    INSERT INTO mcp_scene_exposures(agent_id, enabled, updated_by, updated_at)
                    VALUES ('hr-self-service', TRUE, 'admin', ?)
                    """).param(OLD).update();
            seedBlobs(jdbc);
            var cleanup = store.getBean(DbRetentionCleanup.class);

            assertThat(cleanup.purge(90, 2)).isEqualTo(new DbRetentionCleanup.Result(3, 2, 3, 3));
            assertThat(cleanup.purge(90, 2)).isEqualTo(new DbRetentionCleanup.Result(0, 0, 0, 0));
            assertThat(jdbc.sql("SELECT session_key FROM sessions").query(String.class).list())
                    .containsExactlyInAnyOrder("running", "leased", "parked", "fresh", "inbox", "fence", "unknown");
            assertThat(jdbc.sql("SELECT sha256_hex FROM content_blobs").query(String.class).list())
                    .containsExactlyInAnyOrder(PROMPT, TOOLS, FRESH);
            assertThat(jdbc.sql("SELECT trace_id FROM mcp_call_audits").query(String.class).list()).containsExactly("fresh");
            assertThat(jdbc.sql("SELECT enabled FROM mcp_scene_exposures").query(Boolean.class).single()).isTrue();
            assertThat(jdbc.sql("SELECT target_id FROM audit_logs").query(String.class).list()).containsExactly("fresh");
            assertThat(jdbc.sql("""
                    SELECT session_key FROM events UNION ALL SELECT session_key FROM inbox_commands
                    UNION ALL SELECT session_key FROM decisions_index UNION ALL SELECT session_key FROM registers
                    UNION ALL SELECT session_key FROM writer_leases
                    """).query(String.class).list()).noneMatch(key -> key.startsWith("expired"));
            assertThat(jdbc.sql("SELECT plugin_id FROM plugin_states").query(String.class).list()).containsExactly("permanent");
            assertThat(jdbc.sql("SELECT turn_count FROM cost_daily").query(Long.class).list()).containsExactly(42L);
        }
    }

    @Test
    @Timeout(30)
    void skipsConcurrentWritersAndRechecksExpiryAndPendingWorkAfterSelection() {
        try (var database = new DbTestDatabase(); var store = database.startStoreContext()) {
            var jdbc = database.jdbc();
            insertSession(jdbc, "locked", "IDLE", OLD);
            insertSession(jdbc, "requeued", "IDLE", OLD);
            insertSession(jdbc, "boundary", "IDLE", OLD);
            blob(jdbc, EXPIRED, OLD);
            var mapper = store.getBean(RetentionMapper.class);
            var cleanup = store.getBean(DbRetentionCleanup.class);
            var transaction = new TransactionTemplate(store.getBean(PlatformTransactionManager.class));

            transaction.executeWithoutResult(status -> {
                var cutoff = mapper.cutoff(90);
                assertThat(mapper.lockExpiredSessions(cutoff, 10)).containsExactly("boundary", "locked", "requeued");
                pending(jdbc, "requeued", "inbox");
                jdbc.sql("UPDATE sessions SET last_activity_at = :cutoff WHERE session_key = 'boundary'")
                        .param("cutoff", cutoff).update();
                assertThat(mapper.recheck(cutoff, List.of("boundary", "requeued"))).isEmpty();
                jdbc.sql("UPDATE content_blobs SET last_seen_at = CURRENT_TIMESTAMP").update();
                // 另一连接不能清理被当前事务占用的会话或刚刷新的快照。
                assertThat(cleanup.purge(90, 2)).isEqualTo(new DbRetentionCleanup.Result(0, 0, 0, 0));
            });
            assertThat(cleanup.purge(90, 2)).isEqualTo(new DbRetentionCleanup.Result(2, 0, 0, 0));
            assertThat(jdbc.sql("SELECT session_key FROM sessions").query(String.class).list()).containsExactly("requeued");
        }
    }

    @Test
    void restoresChildrenIfTheFinalDeleteFails() {
        try (var database = new DbTestDatabase(); var store = database.startStoreContext()) {
            var jdbc = database.jdbc();
            seedSessions(jdbc);
            event(jdbc, "expired1", "session/start", "{}");
            jdbc.sql("""
                    CREATE FUNCTION reject_cleanup() RETURNS TRIGGER AS $$
                    BEGIN
                        RAISE EXCEPTION 'fixture';
                    END
                    $$ LANGUAGE plpgsql
                    """).update();
            jdbc.sql("""
                    CREATE TRIGGER reject_cleanup BEFORE DELETE ON sessions
                    FOR EACH ROW EXECUTE PROCEDURE reject_cleanup()
                    """).update();
            var cleanup = store.getBean(DbRetentionCleanup.class);
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> cleanup.purge(90, 20))
                    .isInstanceOf(DataAccessException.class);
            assertThat(jdbc.sql("""
                    SELECT COUNT(*) FROM sessions s
                    JOIN writer_leases l ON l.session_key = s.session_key
                    JOIN inbox_commands i ON i.session_key = s.session_key
                    JOIN decisions_index d ON d.session_key = s.session_key
                    JOIN registers r ON r.session_key = s.session_key
                    JOIN events e ON e.session_key = s.session_key
                    WHERE s.session_key = 'expired1'
                    """).query(Integer.class).single()).isOne();
        }
    }

    private static void seedSessions(JdbcClient jdbc) {
        for (String key : new String[]{"expired1", "expired2", "expired3", "leased", "inbox", "fence", "unknown"}) {
            insertSession(jdbc, key, "IDLE", OLD);
        }
        insertSession(jdbc, "running", "RUNNING", OLD);
        insertSession(jdbc, "parked", "PARKED", OLD);
        insertSession(jdbc, "fresh", "IDLE", RECENT);
        jdbc.sql("""
                INSERT INTO writer_leases (session_key, holder_pod, expires_at)
                VALUES ('leased', 'writer', :recent), ('expired1', 'writer', :old)
                """).param("recent", RECENT).param("old", OLD).update();
        pending(jdbc, "inbox", "inbox");
        pending(jdbc, "fence", "x/core/uncertain-effect-fence");
        pending(jdbc, "expired1", "budget.state");
        jdbc.sql("INSERT INTO inbox_commands (client_id, command_id, session_key) VALUES ('c', 'r', 'expired1')").update();
        event(jdbc, "parked", "turn/end", "{\"turn\":1,\"reason\":\"parked\"}");
        jdbc.sql("""
                INSERT INTO decisions_index (decision_id, session_key, turn_no, pinned_agent_rev, kind, group_id,
                    requester_rlzy_id, requester_name, agent_id, tool_name, tool_use_id, summary, args_preview,
                    forbid_self_approval, status, expires_at)
                SELECT session_key, session_key, 1, 1, kind, 'group', 'RL000001', '测试员工', 'agent', 'tool', 'call', '申请',
                       '{}', TRUE, status, :old
                FROM (VALUES ('parked', 'TOOL_APPROVAL', 'APPROVED'), ('unknown', 'UNKNOWN_OUTCOME', 'EXPIRED'),
                             ('expired1', 'UNKNOWN_OUTCOME', 'REJECTED')) fixture(session_key, kind, status)
                """).param("old", OLD).update();
    }

    private static void seedBlobs(JdbcClient jdbc) {
        blob(jdbc, PROMPT, OLD);
        blob(jdbc, TOOLS, OLD);
        blob(jdbc, EXPIRED, OLD);
        blob(jdbc, "e".repeat(64), OLD);
        blob(jdbc, FRESH, RECENT);
        event(jdbc, "fresh", "request/header", """
                {"promptSectionsBlobHash":"%s","toolSchemasBlobHash":"%s"}
                """.formatted(PROMPT, TOOLS));
        event(jdbc, "expired1", "request/header", "{\"toolSchemasBlobHash\":\"" + EXPIRED + "\"}");
    }

    private static void seedAuditAndPermanentRows(JdbcClient jdbc) {
        jdbc.sql("""
                INSERT INTO audit_logs (actor_rlzy_id, action, target_type, target_id, detail, created_at)
                SELECT 'RL000001', 'FIXTURE', 'test', target, '{}', created
                FROM (VALUES ('one', :old), ('two', :old), ('three', :old), ('fresh', :recent)) fixture(target, created)
                """).param("old", OLD).param("recent", RECENT).update();
        jdbc.sql("INSERT INTO plugin_states (plugin_id, updated_by, updated_at) VALUES ('permanent', 'test', :old)")
                .param("old", OLD).update();
        jdbc.sql("""
                INSERT INTO cost_daily (stat_date, dept_id, agent_id, model, turn_count)
                VALUES ('2020-01-01', 'dept', 'agent', 'model', 42)
                """).update();
    }

    private static void insertSession(JdbcClient jdbc, String key, String state, OffsetDateTime activity) {
        jdbc.sql("""
                INSERT INTO sessions (session_key, owner_rlzy_id, owner_name, agent_id, last_agent_revision,
                                      run_state, last_activity_at)
                VALUES (:key, 'RL000001', '测试员工', 'agent', 1, :state, :activity)
                """).param("key", key).param("state", state).param("activity", activity).update();
    }

    private static void pending(JdbcClient jdbc, String key, String register) {
        jdbc.sql("""
                INSERT INTO registers (session_key, register, register_key, seq, value, pending)
                VALUES (:key, :register, 'test', 1, '{"pending":true}', TRUE)
                """).param("key", key).param("register", register).update();
    }

    private static void blob(JdbcClient jdbc, String hash, OffsetDateTime lastSeen) {
        jdbc.sql("INSERT INTO content_blobs VALUES (:hash, 'TOOL_SCHEMAS', '[]', :seen, :seen)")
                .param("hash", hash).param("seen", lastSeen).update();
    }

    private static void event(JdbcClient jdbc, String key, String type, String data) {
        jdbc.sql("""
                INSERT INTO events (session_key, seq, type, origin, trust, data, actor, integrity_mode, digest)
                VALUES (:key, 1, :type, 'SYSTEM', 'TRUSTED', :data, '{}', 'ANCHOR', REPEAT('f', 64))
                """).param("key", key).param("type", type).param("data", data).update();
    }
}
