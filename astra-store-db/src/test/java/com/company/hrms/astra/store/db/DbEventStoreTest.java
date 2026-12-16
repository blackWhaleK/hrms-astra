package com.company.hrms.astra.store.db;

import com.company.hrms.astra.core.SessionRuntime;
import com.company.hrms.astra.ledger.EventStore.PendingEvent;
import com.company.hrms.astra.ledger.LedgerIntegrityVerifier;
import com.company.hrms.astra.ledger.RegisterCell;
import com.company.hrms.astra.protocol.Aes256Gcm;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.protocol.Event;
import com.company.hrms.astra.protocol.OpState;
import com.company.hrms.astra.protocol.Origin;
import com.company.hrms.astra.protocol.Trust;
import com.company.hrms.astra.store.db.mapper.AdminReportMapper;
import com.company.hrms.astra.store.db.mapper.SessionMapper.SessionRow;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static com.company.hrms.astra.protocol.EventTypes.*;
import static com.company.hrms.astra.store.db.DbTestEvents.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DbEventStoreTest {
    @Test
    void roundTripsCiphertextSourcesAndMicrosecondHash() {
        try (var database = new DbTestDatabase()) {
            var store = database.eventStore();
            var cipher = new Aes256Gcm(new byte[32]);
            byte[] plaintext = "{\"amount\":51234}".getBytes(UTF_8);
            byte[] aad = SessionRuntime.detailsAad(SESSION, 2);
            byte[] encrypted = cipher.encrypt(plaintext, aad);
            var sensitive = new Event(SESSION, 2, USER_MESSAGE, Event.MAIN_LANE, Origin.PRINCIPAL, Trust.TRUSTED,
                    null, null, List.of(1L), false, object().put("summaryText", "受保护明细"), object().put("amount", 51234),
                    OWNER, AT.plusSeconds(1));
            var appended = store.append(batch(SESSION, 0, row(start(SESSION)), new PendingEvent(sensitive, encrypted)));
            database.jdbc().sql("""
                    UPDATE events SET source_seqs = NULL WHERE session_key = :key AND seq = 1
                    """).param("key", SESSION).update();
            var restored = store.load(SESSION);
            var result = restored.events().get(1);
            assertThat(restored.head()).isEqualTo(appended.head());
            assertThat(LedgerIntegrityVerifier.verify(SESSION, restored.events())).isEqualTo(appended.head());
            assertThat(result.event().at()).isEqualTo(Instant.parse("2026-12-05T10:20:31.123456Z"));
            assertThat(result.event().actor()).isEqualTo(OWNER);
            assertThat(result.event().sourceEventSeqs()).containsExactly(1L);
            assertThat(result.event().uiDetails()).isNull();
            assertThat(result.event().data().toString()).doesNotContain("51234");
            assertThat(result.detailsEnc()).containsExactly(encrypted);
            assertThat(cipher.decrypt(result.detailsEnc(), aad)).containsExactly(plaintext);

            database.jdbc().sql("""
                    UPDATE events SET details_enc = :changed WHERE session_key = :key AND seq = 2
                    """).param("changed", new byte[]{1, 2, 3}).param("key", SESSION).update();
            assertCode(() -> store.load(SESSION), ErrorCode.E_LEDGER_INTEGRITY);
        }
    }

    @Test
    void mapsAnInvalidPersistedActorToLedgerIntegrityError() {
        try (var database = new DbTestDatabase()) {
            var store = database.eventStore();
            store.append(batch(SESSION, 0, row(start(SESSION))));
            database.jdbc().sql("""
                    UPDATE events SET actor = '{}' WHERE session_key = :key
                    """).param("key", SESSION).update();
            assertCode(() -> store.load(SESSION), ErrorCode.E_LEDGER_INTEGRITY);
        }
    }

    @Test
    void commitsProgramCounterWithSessionHeadAndRemovesItOnTurnEnd() {
        try (var database = new DbTestDatabase()) {
            var store = database.eventStore();
            var startTurn = row(event(SESSION, 2, TURN_START, object().put("turn", 1).put("agentRevision", 3)));
            assertCode(() -> store.append(batch(SESSION, 0, row(start(SESSION)), startTurn)), ErrorCode.E_RELATION);
            assertThat(store.load(SESSION).events()).isEmpty();

            var op = new OpState(1, 0, 3, new OpState.Control(OpState.ControlStatus.RUNNING), false,
                    new OpState.Phase(OpState.PhaseKind.CHECKPOINT, null));
            var cell = row(register(event(SESSION, 3, OP_MARK, JSON.valueToTree(op)), OpState.REGISTER, OpState.REGISTER_KEY));
            store.append(batch(SESSION, 0, row(start(SESSION)), startTurn, cell));
            assertThat(store.load(SESSION).state().registers()).containsKey(new RegisterCell.Key("op.state", "main"));
            assertThat(sessionValue(database, "RUNNING")).isEqualTo(3);

            store.append(batch(SESSION, 3, row(event(SESSION, 4, TURN_END, object().put("turn", 1)))));
            assertThat(store.load(SESSION).state().registers()).isEmpty();
            assertThat(sessionValue(database, "IDLE")).isEqualTo(3);
            var at = database.jdbc().sql("""
                    SELECT last_activity_at FROM sessions WHERE session_key = :key
                    """).param("key", SESSION).query(java.time.OffsetDateTime.class).single();
            assertThat(at.toInstant()).isEqualTo(Instant.parse("2026-12-05T10:20:33.123456Z"));
        }
    }

    @Test
    void countsShanghaiUsageOnceAcrossConcurrentSessionsAndSkipsApprovalResume() {
        try (var database = new DbTestDatabase(); var context = database.startStoreContext()) {
            var manager = context.getBean(PlatformTransactionManager.class);
            var reports = context.getBean(AdminReportMapper.class);
            var projector = new DailyUsage(reports, manager);
            var transaction = new TransactionTemplate(manager);
            var session = new SessionRow(
                    0, null, 1, "ACTIVE", "  ", "agent", "astra.default");
            var cost = new Event(SESSION, 1, COST_LEDGER, Event.MAIN_LANE, Origin.SYSTEM, Trust.TRUSTED,
                    null, null, List.of(), false, object().put("model", "fixture").put("inputTokens", 32)
                    .put("outputTokens", 7), null, OWNER, Instant.parse("2026-12-06T16:00:00Z"));
            Runnable writer = () -> transaction.executeWithoutResult(status -> {
                projector.add(session, cost);
                projector.add(session, event(SESSION, 2, TURN_START, object().put("trigger", "approval-resume")));
            });
            var first = CompletableFuture.runAsync(writer);
            var second = CompletableFuture.runAsync(writer);
            first.join();
            second.join();
            assertThat(database.jdbc().sql("""
                    SELECT CONCAT(stat_date, ':', dept_id, ':', model, ':', turn_count, ':', input_tokens, ':', output_tokens)
                    FROM cost_daily
                    """).query(String.class).list()).containsExactly("2026-12-07:(unknown):fixture:0:64:14");
        }
    }

    @Test
    void rollsBackRowsAlreadyWrittenWhenACommandConflicts() {
        try (var database = new DbTestDatabase()) {
            var store = database.eventStore();
            store.append(batch(SESSION, 0, row(start(SESSION)), inbox(SESSION)));
            String other = "session_2";
            assertCode(() -> store.append(batch(other, 0, row(start(other)), inbox(other))), ErrorCode.E_RELATION);
            assertThat(store.load(other).events()).isEmpty();
            assertThat(database.jdbc().sql("SELECT COUNT(*) FROM sessions").query(Integer.class).single()).isEqualTo(1);
            assertThat(database.jdbc().sql("SELECT COUNT(*) FROM events").query(Integer.class).single()).isEqualTo(2);
            assertThat(database.jdbc().sql("SELECT COUNT(*) FROM inbox_commands").query(Integer.class).single()).isEqualTo(1);
        }
    }

    private static int sessionValue(DbTestDatabase database, String runState) {
        return database.jdbc().sql("""
                SELECT last_agent_revision FROM sessions WHERE session_key = :key AND run_state = :state
                """).param("key", SESSION).param("state", runState).query(Integer.class).single();
    }

    private static PendingEvent inbox(String key) {
        var event = event(key, 2, INBOX, object().put("pending", true).put("clientId", "client").put("commandId", "1"));
        return row(register(event, INBOX, "command"));
    }

    static void assertCode(Runnable action, ErrorCode code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(AstraException.class,
                failure -> assertThat(failure.code()).isEqualTo(code));
    }
}
