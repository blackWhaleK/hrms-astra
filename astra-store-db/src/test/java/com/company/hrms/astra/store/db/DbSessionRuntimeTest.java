package com.company.hrms.astra.store.db;

import com.company.hrms.astra.core.SessionRuntime;
import com.company.hrms.astra.ledger.LedgerIntegrityVerifier;
import com.company.hrms.astra.protocol.OpState;
import com.company.hrms.astra.spi.loop.LoopContext.ParkedResume;
import com.company.hrms.astra.spi.loop.StepOutcome;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;

import static com.company.hrms.astra.store.db.DbRuntimeFixture.*;
import static com.company.hrms.astra.store.db.DbTestEvents.SESSION;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

class DbSessionRuntimeTest {
    @Test
    void reloadsParkedRuntimeWithCiphertextAndProjectsApprovalAcrossLeaseTakeover() {
        try (var database = new DbTestDatabase(); var successorContext = database.startStoreContext()) {
            var fixture = new DbRuntimeFixture(database);
            var firstLease = park(database, fixture);
            var coldStore = successorContext.getBean(DbEventStore.class);
            var parked = coldStore.load(SESSION);
            assertThat(parked.state().parkedTurn().agentRevision()).isEqualTo(3);
            assertThat(parked.state().registers().keySet()).noneMatch(key -> OpState.REGISTER.equals(key.register()));
            assertThat(sessionState(database)).isEqualTo("PARKED");
            assertThat(fixture.gateway.lastWrite()).isNull();
            assertProtectedPayslip(fixture, coldStore);
            String decisionId = parked.state().decisions().keySet().iterator().next();
            assertDecision(database, decisionId, "PENDING", 1);

            assertThat(database.writerLeases().release(firstLease)).isTrue();
            var leases = successorContext.getBean(DbWriterLeases.class);
            var successor = leases.tryAcquire(SESSION, "pod-b").orElseThrow();
            assertThat(successor.generation()).isEqualTo(firstLease.generation() + 1);

            resumeAndVerifyNextVersion(database, fixture, coldStore.withLease(successor), decisionId);
        }
    }

    private static WriterLease park(DbTestDatabase database, DbRuntimeFixture fixture) {
        var store = database.eventStore();
        var versions = fixture.versions(3);
        fixture.runtime(store, versions, (request, sink) -> { throw new AssertionError("初始化不推理"); });
        var lease = database.writerLeases().tryAcquire(SESSION, "pod-a").orElseThrow();
        var runtime = fixture.runtime(store.withLease(lease), versions, (request, sink) -> toolRequests());
        start(runtime, "1");
        assertThat(runtime.respond()).isEqualTo(StepOutcome.RUNNING);
        assertThat(runtime.drainTools()).isEqualTo(StepOutcome.RUNNING);
        assertThat(runtime.drainTools()).isEqualTo(StepOutcome.PARKED);
        return lease;
    }

    private static void resumeAndVerifyNextVersion(DbTestDatabase database, DbRuntimeFixture fixture,
                                                     DbEventStore store, String decisionId) {
        var models = new ArrayList<String>();
        var runtime = fixture.runtime(store, fixture.versions(3, 4), (request, sink) -> {
            models.add(request.model());
            assertThat(request.messages().toString()).doesNotContain("51234");
            return text();
        });
        assertThat(runtime.resumeParked()).isEqualTo(ParkedResume.WAITING);
        runtime.answer(decisionId, APPROVER, true, "已核实");
        assertDecision(database, decisionId, "APPROVED", 2);
        assertThat(runtime.resumeParked()).isEqualTo(ParkedResume.OPENED);
        assertThat(runtime.opState().orElseThrow().pinnedAgentRevision()).isEqualTo(3);
        assertThat(runtime.drainTools()).isEqualTo(StepOutcome.RUNNING);
        assertThat(runtime.drainTools()).isEqualTo(StepOutcome.RUNNING);
        assertThat(runtime.checkpoint()).isEqualTo(StepOutcome.RUNNING);
        assertThat(runtime.respond()).isEqualTo(StepOutcome.TURN_ENDED);
        assertThat(fixture.gateway.lastWrite().arguments().path("days").asInt()).isEqualTo(2);
        assertDecision(database, decisionId, "CONSUMED", 3);
        assertThat(sessionState(database)).isEqualTo("IDLE");

        start(runtime, "2");
        assertThat(runtime.respond()).isEqualTo(StepOutcome.TURN_ENDED);
        assertThat(models).containsExactly("model-v3", "model-v4");
        assertThat(store.load(SESSION).events()).isNotEmpty();
    }

    private static void assertProtectedPayslip(DbRuntimeFixture fixture, DbEventStore store) {
        var snapshot = store.load(SESSION);
        var event = snapshot.events().stream().filter(row -> row.hasEncryptedDetails()).findFirst().orElseThrow();
        assertThat(event.event().uiDetails()).isNull();
        assertThat(event.event().data().toString()).doesNotContain("51234");
        byte[] aad = SessionRuntime.detailsAad(SESSION, event.event().seq());
        assertThat(new String(fixture.cipher.decrypt(event.detailsEnc(), aad), UTF_8)).contains("51234");
        assertThat(LedgerIntegrityVerifier.verify(SESSION, snapshot.events(), snapshot.head())).isEqualTo(snapshot.head());
    }

    private static void assertDecision(DbTestDatabase database, String id, String status, int revision) {
        var view = database.jdbc().sql("""
                SELECT status, revision, requester_dept_name, args_preview, answer_reason
                FROM decisions_index
                WHERE decision_id = :id
                """).param("id", id).query((rs, row) -> new DecisionView(rs.getString("status"), rs.getInt("revision"),
                rs.getString("requester_dept_name"), rs.getString("args_preview"), rs.getString("answer_reason"))).single();
        assertThat(view).isEqualTo(new DecisionView(status, revision, "部门", view.preview(), revision == 1 ? null : "已核实"));
        assertThat(view.preview()).contains("\"days\":2");
    }

    private static String sessionState(DbTestDatabase database) {
        return database.jdbc().sql("""
                SELECT run_state FROM sessions WHERE session_key = :key
                """).param("key", SESSION).query(String.class).single();
    }

    private record DecisionView(String status, int revision, String department, String preview, String reason) {
    }
}
