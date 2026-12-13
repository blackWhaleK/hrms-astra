package com.company.hrms.astra.store.db;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.company.hrms.astra.protocol.EventTypes.INBOX;
import static com.company.hrms.astra.protocol.EventTypes.USER_MESSAGE;
import static com.company.hrms.astra.store.db.DbEventStoreTest.assertCode;
import static com.company.hrms.astra.store.db.DbTestEvents.*;
import static org.assertj.core.api.Assertions.assertThat;

class DbWriterLeasesTest {
    @Test
    void fencesExpiredAndStaleWritersEvenWhenThePodNameIsReused() {
        try (var database = new DbTestDatabase()) {
            var store = database.eventStore();
            store.append(batch(SESSION, 0, row(start(SESSION))));
            var leases = database.writerLeases();
            var first = leases.tryAcquire(SESSION, "pod-a").orElseThrow();
            var renewed = leases.renew(first, Duration.ofSeconds(60)).orElseThrow();
            assertThat(renewed.generation()).isEqualTo(first.generation());
            assertThat(renewed.expiresAt()).isAfter(first.expiresAt());
            assertThat(leases.tryAcquire(SESSION, "pod-b")).isEmpty();

            assertThat(leases.release(first)).isTrue();
            var second = leases.tryAcquire(SESSION, "pod-a").orElseThrow();
            assertThat(second.generation()).isEqualTo(first.generation() + 1);
            assertThat(leases.renew(first)).isEmpty();
            var pending = batch(SESSION, 1, row(event(SESSION, 2, USER_MESSAGE, object().put("text", "新的消息"))));
            assertCode(() -> store.withLease(first).append(pending), ErrorCode.E_FORBIDDEN);

            database.jdbc().sql("""
                    UPDATE writer_leases
                    SET expires_at = CLOCK_TIMESTAMP() - INTERVAL '1 second'
                    WHERE session_key = :key
                    """).param("key", SESSION).update();
            assertCode(() -> store.withLease(second).append(pending), ErrorCode.E_FORBIDDEN);
            assertThat(store.load(SESSION).head().seq()).isEqualTo(1);

            var third = leases.tryAcquire(SESSION, "pod-b").orElseThrow();
            assertThat(third.generation()).isEqualTo(second.generation() + 1);
            assertThat(leases.release(second)).isFalse();
            var wrongPod = new WriterLease(SESSION, second.holderPod(), third.generation(), third.expiresAt());
            assertCode(() -> store.withLease(wrongPod).append(pending), ErrorCode.E_FORBIDDEN);
            assertThat(store.withLease(third).append(pending).head().seq()).isEqualTo(2);
        }
    }

    @Test
    void rollsBackTheEntireAppendWhenTheLeaseExpiresBeforeCommit() {
        try (var database = new DbTestDatabase()) {
            var store = database.eventStore();
            var initial = store.append(batch(SESSION, 0, row(start(SESSION))));
            var lease = database.writerLeases().tryAcquire(SESSION, "pod-a").orElseThrow();
            expireLeaseAfterEventInsert(database);

            var command = event(SESSION, 2, INBOX, object().put("pending", true)
                    .put("clientId", "client").put("commandId", "1"));
            var pending = batch(SESSION, 1, row(register(command, INBOX, "command")));
            assertCode(() -> store.withLease(lease).append(pending), ErrorCode.E_FORBIDDEN);

            // 序列变更不会回滚，证明已进入事件写入阶段，再由末次复核拒绝。
            var jdbc = database.jdbc();
            assertThat(jdbc.sql("SELECT is_called FROM append_entered").query(Boolean.class).single()).isTrue();
            assertThat(jdbc.sql("SELECT COUNT(*) FROM inbox_commands").query(Integer.class).single()).isZero();
            assertThat(store.load(SESSION)).isEqualTo(initial);
            assertThat(database.writerLeases().renew(lease)).isPresent();
        }
    }

    private static void expireLeaseAfterEventInsert(DbTestDatabase database) {
        var jdbc = database.jdbc();
        jdbc.sql("CREATE SEQUENCE append_entered").update();
        jdbc.sql("""
                CREATE FUNCTION expire_lease_after_event() RETURNS TRIGGER AS $$
                BEGIN
                    PERFORM NEXTVAL('append_entered');
                    UPDATE writer_leases
                    SET expires_at = CLOCK_TIMESTAMP()
                    WHERE session_key = NEW.session_key;
                    RETURN NEW;
                END
                $$ LANGUAGE plpgsql
                """).update();
        jdbc.sql("""
                CREATE TRIGGER expire_lease_after_event
                AFTER INSERT ON events
                FOR EACH ROW EXECUTE PROCEDURE expire_lease_after_event()
                """).update();
    }

    @Test
    void permitsOnlyOneConcurrentLeaseAndOneAppendAtExpectedHead() throws Exception {
        try (var database = new DbTestDatabase(); var secondContext = database.startStoreContext()) {
            var store = database.eventStore();
            store.append(batch(SESSION, 0, row(start(SESSION))));
            var first = database.writerLeases();
            var second = secondContext.getBean(DbWriterLeases.class);
            var outcomes = race(() -> first.tryAcquire(SESSION, "pod-a"), () -> second.tryAcquire(SESSION, "pod-b"));
            var winners = outcomes.stream().flatMap(java.util.Optional::stream).toList();
            assertThat(winners).hasSize(1);

            var lease = winners.get(0);
            var a = store.withLease(lease);
            var b = secondContext.getBean(DbEventStore.class).withLease(lease);
            var results = race(() -> append(a, "甲"), () -> append(b, "乙"));
            assertThat(results).containsExactlyInAnyOrder(true, false);
            var restored = store.load(SESSION);
            assertThat(restored.events()).hasSize(2);
            assertThat(restored.events().get(1).event().data().path("text").textValue()).isIn("甲", "乙");
        }
    }

    private static boolean append(DbEventStore store, String text) {
        try {
            store.append(batch(SESSION, 1, row(event(SESSION, 2, USER_MESSAGE, object().put("text", text)))));
            return true;
        } catch (AstraException failure) {
            assertThat(failure.code()).isEqualTo(ErrorCode.E_RELATION);
            return false;
        }
    }

    private static <T> List<T> race(Callable<T> first, Callable<T> second) throws Exception {
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var a = pool.submit(() -> runAfter(start, first));
            var b = pool.submit(() -> runAfter(start, second));
            start.countDown();
            return List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }

    private static <T> T runAfter(CountDownLatch start, Callable<T> task) throws Exception {
        assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
        return task.call();
    }
}
