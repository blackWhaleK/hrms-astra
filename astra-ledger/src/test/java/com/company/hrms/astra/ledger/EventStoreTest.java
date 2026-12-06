package com.company.hrms.astra.ledger;

import com.company.hrms.astra.protocol.Aes256Gcm;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.Event;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.company.hrms.astra.ledger.LedgerTestEvents.*;
import static com.company.hrms.astra.ledger.ReducerTest.assertRelation;
import static com.company.hrms.astra.protocol.EventTypes.*;
import static org.assertj.core.api.Assertions.assertThat;

class EventStoreTest {

    @Test
    void commitPreviewsWholeBatchAndPublishesRegistersAndEventsTogether() {
        EventStore store = new InMemoryEventStore();
        var checkpoint = register(event(3, OP_MARK, OpStateVerifierTest.op("checkpoint", 0)), TurnReducer.OP_CELL);

        assertRelation(() -> store.append(batch(0, pending(start()), pending(turn()))));
        assertThat(store.load(KEY).events()).isEmpty();
        assertRelation(() -> store.append(batch(0, pending(start()), pending(event(3, USER_MESSAGE, json())))));
        assertThat(store.readRegisters(KEY)).isEmpty();

        var snapshot = store.append(batch(0, pending(start()), pending(turn()), pending(checkpoint)));
        assertThat(store.readEvents(KEY, 1, 1)).extracting(row -> row.event().seq()).containsExactly(2L);
        assertThat(store.readRegisters(KEY)).containsKey(TurnReducer.OP_CELL);
        assertThat(LedgerSnapshot.restore(KEY, snapshot.head(), snapshot.events(), snapshot.state().registers()).state())
                .isEqualTo(snapshot.state());
        assertRelation(() -> LedgerSnapshot.restore(KEY, snapshot.head(), snapshot.events(), java.util.Map.of()));
        assertRelation(() -> store.append(batch(2, pending(event(3, USER_MESSAGE, json())))));

        var closed = store.append(batch(3, pending(event(4, TURN_END, json().put("turn", 1)))));
        assertThat(closed.state().registers()).isEmpty();
        assertThat(snapshot.state().registers()).containsKey(TurnReducer.OP_CELL);
    }

    @Test
    void keepsEncryptedDetailsOnlyAndDefensivelyCopiesBytes() {
        EventStore store = new InMemoryEventStore();
        var cipher = new Aes256Gcm(new byte[32]);
        byte[] data = "{\"amount\":51234}".getBytes(StandardCharsets.UTF_8);
        byte[] aad = KEY.getBytes(StandardCharsets.UTF_8);
        byte[] encrypted = cipher.encrypt(data, aad);
        var secured = new Event(KEY, 2, USER_MESSAGE, Event.MAIN_LANE, start().origin(), start().trust(),
                null, null, java.util.List.of(), false, json(), json().put("amount", 51234), ACTOR, start().at());
        var pending = new EventStore.PendingEvent(secured, encrypted);
        encrypted[0] ^= 1;

        var snapshot = store.append(batch(0, pending(start()), pending));
        var stored = snapshot.events().get(1);
        byte[] mutatedRead = stored.detailsEnc();
        mutatedRead[0] ^= 1;

        assertThat(stored.event().uiDetails()).isNull();
        assertThat(cipher.decrypt(stored.detailsEnc(), aad)).containsExactly(data);
        assertThat(LedgerIntegrityVerifier.verify(KEY, snapshot.events(), snapshot.head())).isEqualTo(snapshot.head());
        LedgerIntegrityVerifierTest.assertIntegrity(() -> new InMemoryEventStore().append(
                batch(0, pending(start()), pending(secured))), 2);
    }

    @Test
    void hashesTheTimestampThatCanBeReadBackFromStorage() {
        Event source = event(2, INBOX, json());
        Instant time = Instant.parse("2026-12-05T10:00:00.123456789Z");
        var input = new Event(KEY, source.seq(), source.type(), source.lane(), source.origin(), source.trust(),
                "inbox", "main", source.sourceEventSeqs(), false, source.data(), null, ACTOR, time);
        var snapshot = new InMemoryEventStore().append(batch(0, pending(start()), pending(input)));
        var persisted = snapshot.events().get(1).event();
        var cell = snapshot.state().registers().get(new RegisterCell.Key("inbox", "main"));
        assertThat(persisted.at()).isEqualTo("2026-12-05T10:00:00.123456Z");
        assertThat(cell.updatedAt()).isEqualTo(persisted.at());
        assertThat(LedgerIntegrityVerifier.verify(KEY, snapshot.events(), snapshot.head())).isEqualTo(snapshot.head());
    }

    @Test
    void allowsOnlyOneWriterAtTheSameExpectedSequence() throws Exception {
        EventStore store = new InMemoryEventStore();
        store.append(batch(0, pending(start())));
        var pool = Executors.newFixedThreadPool(2);
        var ready = new CountDownLatch(1);
        try {
            var first = pool.submit(() -> tryAppend(store, ready));
            var second = pool.submit(() -> tryAppend(store, ready));
            ready.countDown();
            assertThat(new boolean[]{first.get(5, TimeUnit.SECONDS), second.get(5, TimeUnit.SECONDS)})
                    .containsExactlyInAnyOrder(true, false);
            assertThat(store.load(KEY).head().seq()).isEqualTo(2);
        } finally {
            pool.shutdownNow();
        }
    }

    private static boolean tryAppend(EventStore store, CountDownLatch ready) throws InterruptedException {
        if (!ready.await(5, TimeUnit.SECONDS)) {
            throw new AssertionError("写入任务未启动");
        }
        try {
            store.append(batch(1, pending(event(2, USER_MESSAGE, json()))));
            return true;
        } catch (AstraException failure) {
            assertThat(failure.code()).isEqualTo(com.company.hrms.astra.protocol.ErrorCode.E_RELATION);
            return false;
        }
    }

    static EventStore.AppendBatch batch(long expectedSeq, EventStore.PendingEvent... events) {
        return new EventStore.AppendBatch(KEY, expectedSeq, Arrays.asList(events));
    }

    static EventStore.PendingEvent pending(Event event) {
        return new EventStore.PendingEvent(event, null);
    }
}
