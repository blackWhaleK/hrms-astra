package com.company.hrms.astra.core;

import com.company.hrms.astra.ledger.InMemoryEventStore;
import com.company.hrms.astra.protocol.Actor;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class SessionJournalTest {
    @Test
    void permitsOtherSessionsWhileOneSessionHoldsItsWriteMonitor() throws Exception {
        var store = new InMemoryEventStore();
        var a = journal(store, "a");
        var b = journal(store, "b");
        var anotherA = journal(store, "a");
        var acquired = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var holding = pool.submit(() -> a.update(batch -> {
                acquired.countDown();
                await(release);
                return true;
            }));
            await(acquired);
            var untouched = pool.submit(() -> new InboxManager(b).enqueue(
                    new InboxManager.Command("client", "1", InboxManager.Kind.PROMPT, "另一会话")));
            assertThat(untouched.get(5, TimeUnit.SECONDS)).isTrue();
            assertThat(anotherA.schedulingMonitor()).isSameAs(a.schedulingMonitor());
            release.countDown();
            assertThat(holding.get(5, TimeUnit.SECONDS)).isTrue();
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    private static SessionJournal journal(InMemoryEventStore store, String key) {
        return new SessionJournal(store, new SessionJournal.Identity(key, "hr",
                new Actor("RL01", "员工", null, null, List.of())), Clock.systemUTC());
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException cause) {
            Thread.currentThread().interrupt();
            throw new AssertionError(cause);
        }
    }
}
