package com.company.hrms.astra.server;

import com.company.hrms.astra.ledger.EventStore;
import com.company.hrms.astra.ledger.RegisterCell;
import com.company.hrms.astra.protocol.Event;
import com.company.hrms.astra.protocol.Origin;
import com.company.hrms.astra.protocol.Trust;
import com.company.hrms.astra.server.ServerIntegrationTest.Api;
import com.company.hrms.astra.server.ServerIntegrationTest.Infrastructure;
import com.company.hrms.astra.server.ServerIntegrationTest.LiveStream;
import com.company.hrms.astra.store.db.DbEventStore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;

import javax.sql.DataSource;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static com.company.hrms.astra.protocol.EventTypes.DECISION_STATE;
import static com.company.hrms.astra.protocol.EventTypes.TOOL_RESULT;
import static com.company.hrms.astra.server.ServerIntegrationTest.api;
import static com.company.hrms.astra.server.FaultingWriteGateway.Mode.*;
import static org.assertj.core.api.Assertions.assertThat;

class ReconciliationIntegrationTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String OWNER = "RL000001";
    private static final String OTHER_ADMIN = "RL000010";
    private static final String APPROVER = "RL000009";
    private static final String APPROVALS = "/api/v1/approvals";
    private static final String RECONCILE = "/api/v1/admin/reconcile";
    private static final String CONFIRMED_CREATED = "CONFIRMED_CREATED";
    private static final String CONFIRMED_NOT_CREATED = "CONFIRMED_NOT_CREATED";
    private static final String PHONE = "13600009999";
    private static final String REASON = "已向下游核实。";
    private static final String ARGUMENTS = """
            {"leave_type":"ANNUAL","start_date":"2026-12-15","end_date":"2026-12-16","reason":"联络号码 %s"}
            """.formatted(PHONE);

    @Test
    @Timeout(100)
    void settlesTimeoutByOriginalKeyAndReconcilesBothUnknownOutcomesThroughAdminApi() throws Exception {
        try (var resources = new Infrastructure(); var model = model();
             var application = launch(resources, model, "reconcile-api", false)) {
            var api = api(application);
            registerApprover(api);
            var db = database(application);
            var gateway = application.getBean(FaultingWriteGateway.class);
            verifyTimeoutFindsReceipt(api, db, gateway);
            verifyUnknownCanBeResubmittedAfterAdminReconciliation(application, api, db, gateway);
            verifyExistingOrderCanBeReconciled(api, db, gateway);
            verifyExpiredToolApprovalIsStillTerminal(application, api);
        }
    }

    @Test
    @Timeout(100)
    void coldReplicaLooksUpTheCommittedIntentWithoutExecutingTheWriteHandler() throws Exception {
        try (var resources = new Infrastructure(); var model = model();
             var original = launch(resources, model, "writer-a", true)) {
            var apiA = api(original);
            registerApprover(apiA);
            var gatewayA = original.getBean(FaultingWriteGateway.class);
            var parked = requestApproval(apiA, create(apiA), "cold");
            gatewayA.mode = CRASH_AFTER_COMMIT;
            approve(apiA, parked);
            assertThat(gatewayA.crashed.await(15, TimeUnit.SECONDS)).isTrue();
            String effectId = gatewayA.writes.get(0).effectId();
            var dbA = database(original);
            assertThat(receipt(dbA, effectId).get(0)).isNotBlank();
            assertThat(effectOutcomes(dbA, parked.session())).isEmpty();
            assertThat(gatewayA.lookups).isEmpty();
            stopReplica(original);

            try (var successor = launch(resources, model, "writer-b", false);
                 var stream = new LiveStream(api(successor).stream(parked.session().path(), parked.seq(), null, OWNER))) {
                awaitCompleted(stream);
                var dbB = database(successor);
                var gatewayB = successor.getBean(FaultingWriteGateway.class);
                assertThat(gatewayB.writes).isEmpty();
                assertThat(gatewayB.lookups).extracting(lookup -> lookup.effectId()).containsExactly(effectId);
                assertRecovered(dbB, parked.session(), effectId);
                assertThat(dbB.sql("SELECT holder_pod FROM writer_leases WHERE session_key = :key")
                        .param("key", parked.session().key()).query(String.class).single()).startsWith("writer-b-");
                assertThat(api(successor).get(RECONCILE, OTHER_ADMIN, 200)).isEmpty();
            }
        }
    }

    private static void verifyTimeoutFindsReceipt(Api api, JdbcClient db, FaultingWriteGateway gateway) throws Exception {
        var parked = requestApproval(api, create(api), "timeout");
        gateway.mode = TIMEOUT_AFTER_COMMIT;
        finishApproved(api, parked);
        String key = gateway.writes.get(0).effectId();
        assertThat(gateway.writes).hasSize(1);
        assertThat(gateway.lookups).extracting(lookup -> lookup.effectId()).containsExactly(key);
        assertRecovered(db, parked.session(), key);
        assertThat(api.get(RECONCILE, OTHER_ADMIN, 200)).isEmpty();
    }

    private static void verifyUnknownCanBeResubmittedAfterAdminReconciliation(ConfigurableApplicationContext context,
                                                                             Api api, JdbcClient db,
                                                                             FaultingWriteGateway gateway) throws Exception {
        var parked = requestApproval(api, create(api), "no-order");
        gateway.mode = LOST_BEFORE_COMMIT;
        long completed = finishApproved(api, parked);
        String originalKey = gateway.writes.get(1).effectId();
        assertThat(gateway.lookups.get(1).effectId()).isEqualTo(originalKey);
        assertThat(effectOutcomes(db, parked.session())).containsExactly("unknown");
        try (var stream = new LiveStream(api.stream(parked.session().path(), completed, null, OWNER))) {
            send(api, parked.session(), "same-before-reconcile");
            var blocked = stream.await("ledger", event -> TOOL_RESULT.equals(event.path("type").asText()));
            assertThat(blocked.data().at("/data/errorCode").asText()).isEqualTo("E_VERIFICATION_REQUIRED");
            awaitCompleted(stream);
        }
        assertThat(gateway.writes).hasSize(2);
        assertThat(db.sql("SELECT COUNT(*) FROM mock_hrms_write_receipts WHERE effect_id = :key")
                .param("key", originalKey).query(Integer.class).single()).isZero();

        var pending = pendingItem(api, parked.session(), originalKey);
        String decision = pending.path("decisionId").asText();
        assertApiGuards(api, parked, decision);
        markExpired(context, parked.session(), decision);
        assertThat(pendingItem(api, parked.session(), originalKey).path("status").asText()).isEqualTo("EXPIRED");
        verifyAuditFailureRollsBack(api, db, parked.session(), decision, originalKey);

        try (var stream = new LiveStream(api.stream(parked.session().path(), head(db, parked.session()), null, OWNER))) {
            var first = api.postStatus(RECONCILE + "/" + decision, OTHER_ADMIN, answer(CONFIRMED_NOT_CREATED, 2));
            var second = api.postStatus(RECONCILE + "/" + decision, OTHER_ADMIN, answer(CONFIRMED_NOT_CREATED, 2));
            assertThat(List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 409);
            var event = stream.await("ledger", data -> decision.equals(data.at("/data/decisionId").asText())
                    && "manual-reconciliation".equals(data.at("/data/reason").asText()));
            assertThat(event.data().at("/data/pending").booleanValue()).isFalse();
        }
        assertReconciled(api, db, parked.session(), decision, originalKey, "REJECTED", CONFIRMED_NOT_CREATED, 3);

        gateway.mode = HEALTHY;
        finishApproved(api, requestApproval(api, parked.session(), "same-after-reconcile"));
        assertThat(gateway.writes).hasSize(3);
        assertThat(gateway.writes.get(2).effectId()).isNotEqualTo(originalKey);
    }

    private static void verifyExistingOrderCanBeReconciled(Api api, JdbcClient db, FaultingWriteGateway gateway)
            throws Exception {
        var parked = requestApproval(api, create(api), "existing-order");
        gateway.mode = LOOKUP_UNAVAILABLE;
        finishApproved(api, parked);
        String originalKey = gateway.writes.get(3).effectId();
        assertThat(receipt(db, originalKey).get(0)).isNotBlank();
        assertThat(gateway.lookups.get(2).effectId()).isEqualTo(originalKey);
        var pending = pendingItem(api, parked.session(), originalKey);
        String decision = pending.path("decisionId").asText();
        var response = api.post(RECONCILE + "/" + decision, OTHER_ADMIN, answer(CONFIRMED_CREATED, 1), 200);
        assertThat(response).isEqualTo(JSON.createObjectNode().put("decisionId", decision)
                .put("status", "APPROVED").put("revision", 2));
        assertReconciled(api, db, parked.session(), decision, originalKey, "APPROVED", CONFIRMED_CREATED, 2);
        assertThat(gateway.writes).hasSize(4);
    }

    private static void assertApiGuards(Api api, Parked parked, String decision) throws Exception {
        String path = RECONCILE + "/" + decision;
        assertThat(api.get(RECONCILE, APPROVER, 403).path("code").asText()).isEqualTo("E_FORBIDDEN");
        assertThat(api.post(path, APPROVER, answer(CONFIRMED_CREATED, 1), 403).path("code").asText()).isEqualTo("E_FORBIDDEN");
        for (String outcome : List.of(CONFIRMED_CREATED, CONFIRMED_NOT_CREATED)) {
            assertThat(api.post(path, OWNER, answer(outcome, 1), 403).path("code").asText()).isEqualTo("E_FORBIDDEN");
        }
        assertThat(api.post(path, OTHER_ADMIN, answer(CONFIRMED_CREATED, 2), 409).path("code").asText())
                .isEqualTo("E_VERIFICATION_REQUIRED");
        api.post(path, OTHER_ADMIN, """
                {"expectedRevision":1.5,"outcome":"CONFIRMED_CREATED","reason":"核实结果"}
                """, 400);
        api.post(path, OTHER_ADMIN, """
                {"expectedRevision":1,"outcome":"CONFIRMED_CREATED","reason":" "}
                """, 400);
        api.post(RECONCILE + "/" + parked.approvalId(), OTHER_ADMIN, answer(CONFIRMED_CREATED, 1), 403);
        api.post(RECONCILE + "/missing", OTHER_ADMIN, answer(CONFIRMED_CREATED, 1), 403);
        api.get(RECONCILE + "?limit=101", OTHER_ADMIN, 400);
        api.get(RECONCILE + "?offset=-1", OTHER_ADMIN, 400);
    }

    private static void verifyAuditFailureRollsBack(Api api, JdbcClient db, Session session, String decision, String effectId)
            throws Exception {
        long head = head(db, session);
        db.sql("ALTER TABLE audit_logs ADD CONSTRAINT fixture_reject_reconciliation CHECK (action <> 'RECONCILE')").update();
        try {
            api.post(RECONCILE + "/" + decision, OTHER_ADMIN, answer(CONFIRMED_NOT_CREATED, 2), 500);
            assertThat(head(db, session)).isEqualTo(head);
            var item = pendingItem(api, session, effectId);
            assertThat(item.path("revision").asInt()).isEqualTo(2);
            assertThat(item.path("status").asText()).isEqualTo("EXPIRED");
        } finally {
            db.sql("ALTER TABLE audit_logs DROP CONSTRAINT fixture_reject_reconciliation").update();
        }
    }

    private static void verifyExpiredToolApprovalIsStillTerminal(ConfigurableApplicationContext context, Api api)
            throws Exception {
        var parked = requestApproval(api, create(api), "expired-tool-approval");
        markExpired(context, parked.session(), parked.approvalId());
        assertThat(api.post(RECONCILE + "/" + parked.approvalId(), OTHER_ADMIN, answer(CONFIRMED_CREATED, 2), 403)
                .path("code").asText()).isEqualTo("E_FORBIDDEN");
        assertThat(api.post(APPROVALS + "/" + parked.approvalId() + "/answer", APPROVER,
                "{\"approve\":true,\"expectedRevision\":2}", 409).path("code").asText()).isEqualTo("E_VERIFICATION_REQUIRED");
    }

    private static void markExpired(ConfigurableApplicationContext context, Session session, String decisionId) {
        markExpired(context, session.key(), decisionId);
    }

    static void markExpired(ConfigurableApplicationContext context, String key, String decisionId) {
        var store = context.getBean(DbEventStore.class);
        var snapshot = store.load(key);
        var cell = snapshot.state().registers().get(new RegisterCell.Key(DECISION_STATE, decisionId));
        var data = ((ObjectNode) cell.value()).put("status", "EXPIRED").put("revision", 2);
        var owner = snapshot.events().get(0).event().actor();
        var event = new Event(key, snapshot.head().seq() + 1, DECISION_STATE, Event.MAIN_LANE, Origin.SYSTEM,
                Trust.TRUSTED, DECISION_STATE, decisionId, List.of(), false, data, null, owner, Instant.now());
        store.append(new EventStore.AppendBatch(key, snapshot.head().seq(),
                List.of(new EventStore.PendingEvent(event, null))));
    }

    private static JsonNode pendingItem(Api api, Session session, String effectId) throws Exception {
        var items = api.get(RECONCILE, OTHER_ADMIN, 200);
        assertThat(items).hasSize(1);
        var item = items.get(0);
        assertThat(item.path("sessionKey").asText()).isEqualTo(session.key());
        assertThat(item.path("effectId").asText()).isEqualTo(effectId);
        assertThat(item.path("fencePending").asBoolean()).isTrue();
        assertThat(item.toString()).doesNotContain(PHONE, "sessionId", "argsPreview");
        return item;
    }

    private static void assertReconciled(Api api, JdbcClient db, Session session, String decision, String effectId,
                                         String status, String outcome, int revision) throws Exception {
        assertThat(api.get(RECONCILE, OTHER_ADMIN, 200)).isEmpty();
        var completed = api.get(RECONCILE + "?status=COMPLETED&limit=1", OTHER_ADMIN, 200).get(0);
        assertThat(completed.path("decisionId").asText()).isEqualTo(decision);
        assertThat(completed.path("fencePending").asBoolean()).isFalse();
        assertThat(completed.path("revision").asInt()).isEqualTo(revision);
        assertThat(completed.path("status").asText()).isEqualTo(status);
        assertThat(completed.path("answerReason").asText()).isEqualTo(REASON);
        var audit = db.sql("""
                SELECT detail FROM audit_logs WHERE actor_rlzy_id = :actor AND action = 'RECONCILE' AND target_id = :decision
                """).param("actor", OTHER_ADMIN).param("decision", decision).query(String.class).single();
        assertThat(JSON.readTree(audit)).isEqualTo(JSON.createObjectNode().put("decisionId", decision)
                .put("sessionKey", session.key()).put("effectId", effectId).put("outcome", outcome).put("revision", revision));
        assertThat(db.sql("""
                SELECT value FROM registers WHERE session_key = :key
                  AND register = 'x/core/uncertain-effect-fence'
                """).param("key", session.key()).query(String.class).list().stream()
                .map(DatabaseJson::read).filter(row -> decision.equals(row.path("decisionId").asText()))
                .map(row -> row.path("reason").asText())).containsExactly("manual-reconciliation");
    }

    private static void assertRecovered(JdbcClient db, Session session, String effectId) {
        var receipt = receipt(db, effectId);
        assertThat(effectOutcomes(db, session)).containsExactly("ok");
        var summary = db.sql("""
                SELECT data FROM events WHERE session_key = :key AND type = 'tool/result'
                """).param("key", session.key()).query(String.class).single();
        assertThat(DatabaseJson.read(summary).path("summaryText").asText()).contains(receipt.get(0), receipt.get(1));
        assertThat(db.sql("""
                SELECT data FROM events WHERE session_key = :key AND type = 'effect/intent'
                """).param("key", session.key()).query(String.class).list().stream()
                .map(DatabaseJson::read).filter(row -> effectId.equals(row.path("effectId").asText()))).hasSize(1);
    }

    private static List<String> receipt(JdbcClient db, String effectId) {
        return db.sql("SELECT receipt_id, status FROM mock_hrms_write_receipts WHERE effect_id = :key")
                .param("key", effectId).query((row, index) -> List.of(row.getString("receipt_id"), row.getString("status"))).single();
    }

    private static List<String> effectOutcomes(JdbcClient db, Session session) {
        return db.sql("""
                SELECT data FROM events WHERE session_key = :key AND type = 'effect/settled' ORDER BY seq
                """).param("key", session.key()).query(String.class).list().stream()
                .map(row -> DatabaseJson.read(row).path("outcome").asText()).toList();
    }

    private static long head(JdbcClient db, Session session) {
        return db.sql("SELECT head_seq FROM sessions WHERE session_key = :key").param("key", session.key()).query(Long.class).single();
    }

    private static String answer(String outcome, int expectedRevision) {
        return JSON.createObjectNode().put("outcome", outcome).put("expectedRevision", expectedRevision).put("reason", REASON).toString();
    }

    private static void registerApprover(Api api) throws Exception {
        // 故障网关由 SPI 注入，审批组成员资格通过真实后台接口配置。
        api.post("/api/v1/admin/approval-groups/mock-hr-approvers/members", OWNER,
                JSON.createObjectNode().put("rlzy_id", APPROVER).toString(), 200);
    }

    private static Session create(Api api) throws Exception {
        String key = api.post("/api/v1/sessions", OWNER, "{\"agentId\":\"hr-self-service\"}", 201).path("sessionKey").asText();
        return new Session(key, "/api/v1/sessions/" + key);
    }

    private static Parked requestApproval(Api api, Session session, String command) throws Exception {
        long cursor = api.get(session.path(), OWNER, 200).path("headSeq").asLong();
        try (var stream = new LiveStream(api.stream(session.path(), cursor, null, OWNER))) {
            send(api, session, command);
            var parked = stream.await("ledger", event -> isTurnEnd(event, "parked"));
            var approvals = api.get(APPROVALS, APPROVER, 200);
            assertThat(approvals).hasSize(1);
            return new Parked(session, parked.id(), approvals.get(0).path("decisionId").asText());
        }
    }

    private static void send(Api api, Session session, String id) throws Exception {
        api.post(session.path() + "/messages", OWNER,
                JSON.createObjectNode().put("text", id).put("clientId", "reconciliation-it").put("commandId", id).toString(), 202);
    }

    private static void approve(Api api, Parked parked) throws Exception {
        api.post(APPROVALS + "/" + parked.approvalId() + "/answer", APPROVER, "{\"approve\":true,\"expectedRevision\":1}", 200);
    }

    private static long finishApproved(Api api, Parked parked) throws Exception {
        try (var stream = new LiveStream(api.stream(parked.session().path(), parked.seq(), null, OWNER))) {
            approve(api, parked);
            return awaitCompleted(stream);
        }
    }

    private static long awaitCompleted(LiveStream stream) throws Exception {
        return stream.await("ledger", event -> isTurnEnd(event, "completed")).id();
    }

    private static boolean isTurnEnd(JsonNode event, String reason) {
        return "turn/end".equals(event.path("type").asText()) && reason.equals(event.at("/data/reason").asText());
    }

    private static MockOpenAiGateway model() throws Exception {
        return new MockOpenAiGateway(request -> {
            var messages = request.path("messages");
            var last = messages.get(messages.size() - 1);
            if ("tool".equals(last.path("role").asText())) {
                return MockOpenAiGateway.reply("已处理。");
            }
            return MockOpenAiGateway.propose("hr_leave_apply", ARGUMENTS);
        });
    }

    static ConfigurableApplicationContext launch(Infrastructure resources, MockOpenAiGateway model,
                                                         String pod, boolean slowRecovery) {
        var arguments = new ArrayList<>(Arrays.asList(resources.arguments(model.url())));
        arguments.add("--astra.pod-name=" + pod);
        if (slowRecovery) {
            arguments.add("--astra.runtime.recovery-interval-ms=120000");
        }
        return new SpringApplication(AstraServerApplication.class, FaultingWriteGateway.Beans.class)
                .run(arguments.toArray(String[]::new));
    }

    private static JdbcClient database(ConfigurableApplicationContext context) {
        return JdbcClient.create(context.getBean(DataSource.class));
    }

    private static void stopReplica(ConfigurableApplicationContext context) {
        context.close();
    }

    private record Session(String key, String path) {
    }

    private record Parked(Session session, long seq, String approvalId) {
    }
}
