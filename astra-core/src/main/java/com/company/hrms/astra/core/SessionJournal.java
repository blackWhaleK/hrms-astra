package com.company.hrms.astra.core;

import com.company.hrms.astra.ledger.EventStore;
import com.company.hrms.astra.ledger.LedgerSnapshot;
import com.company.hrms.astra.ledger.LedgerState;
import com.company.hrms.astra.ledger.Reducer;
import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.protocol.Event;
import com.company.hrms.astra.protocol.Origin;
import com.company.hrms.astra.protocol.Trust;
import com.company.hrms.astra.spi.SpiChecks;
import com.fasterxml.jackson.databind.JsonNode;

import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Function;

import static com.company.hrms.astra.protocol.EventTypes.SESSION_START;

/** 会话绑定的追加端口，预演业务事件并将一批事件原子提交给账本。 */
final class SessionJournal {
    private static final Map<EventStore, Map<String, SessionLocks>> SESSION_LOCKS = new WeakHashMap<>();
    private final EventStore store;
    private final Identity identity;
    private final Clock clock;
    private final SessionLocks locks;

    SessionJournal(EventStore store, Identity identity, Clock clock) {
        this(store, identity, clock, true);
    }

    SessionJournal(EventStore store, Identity identity, Clock clock, boolean createIfMissing) {
        this.store = store;
        this.identity = identity;
        this.clock = clock;
        synchronized (SESSION_LOCKS) {
            locks = SESSION_LOCKS.computeIfAbsent(store.writingCoordinator(), ignored -> new HashMap<>())
                    .computeIfAbsent(identity.sessionKey(), ignored -> new SessionLocks(new Object(), new Object()));
        }
        update(batch -> {
            if (batch.state().lastSeq() == 0) {
                SpiChecks.require(createIfMissing, "sessionKey");
                batch.add(SESSION_START, CoreJson.object().put("agentId", identity.agentId()));
            } else {
                var first = batch.prior().events().get(0).event();
                SpiChecks.require(first.actor().rlzyId().equals(identity.actor().rlzyId())
                        && first.data().path("agentId").asText().equals(identity.agentId()), "session.identity");
            }
            return null;
        });
    }

    Object schedulingMonitor() {
        return locks.scheduling();
    }

    LedgerSnapshot load() {
        return store.load(identity.sessionKey());
    }

    Identity identity() {
        return identity;
    }

    <T> T update(Function<Batch, T> work) {
        // 仅保护内存预演和提交。模型及 HRMS 网络调用由调用方在临界区外执行。
        synchronized (locks.writing()) {
            var batch = new Batch(load());
            T result = work.apply(batch);
            if (!batch.events.isEmpty()) {
                store.append(new EventStore.AppendBatch(identity.sessionKey(), batch.prior.head().seq(), batch.events));
            }
            return result;
        }
    }

    private record SessionLocks(Object scheduling, Object writing) {
    }

    record Identity(String sessionKey, String agentId, Actor actor) {
        Identity {
            SpiChecks.text(sessionKey, "sessionKey");
            SpiChecks.text(agentId, "agentId");
            SpiChecks.require(actor != null, "actor");
        }
    }

    record Body(String type, JsonNode data, Origin origin, Trust trust) {
    }

    record Register(String name, String key) {
    }

    /** 仅在所属事务中使用的候选事件批次。 */
    final class Batch {
        private final LedgerSnapshot prior;
        private final List<EventStore.PendingEvent> events = new ArrayList<>();
        private LedgerState state;

        private Batch(LedgerSnapshot prior) {
            this.prior = prior;
            state = prior.state();
        }

        LedgerSnapshot prior() {
            return prior;
        }

        LedgerState state() {
            return state;
        }

        long nextSeq() {
            return state.lastSeq() + 1;
        }

        void add(String type, JsonNode data) {
            add(new Body(type, data, Origin.SYSTEM, Trust.TRUSTED), null, null, null);
        }

        void add(String type, JsonNode data, List<Long> sources) {
            add(new Body(type, data, Origin.SYSTEM, Trust.TRUSTED), null, null, null, sources);
        }

        void register(String type, Register cell, JsonNode data) {
            add(new Body(type, data, Origin.SYSTEM, Trust.TRUSTED), cell, null, null);
        }

        void add(Body body, Register cell, Actor actor, byte[] detailsEnc) {
            add(body, cell, actor, detailsEnc, List.of());
        }

        private void add(Body body, Register cell, Actor actor, byte[] detailsEnc, List<Long> sources) {
            var event = new Event(identity.sessionKey(), nextSeq(), body.type(), Event.MAIN_LANE, body.origin(),
                    body.trust(), cell == null ? null : cell.name(), cell == null ? null : cell.key(),
                    sources, body.type().startsWith("x/") || body.type().equals("inbox"), body.data(), null,
                    actor == null ? identity.actor() : actor, clock.instant());
            state = Reducer.reduce(state, event);
            events.add(new EventStore.PendingEvent(event, detailsEnc));
        }
    }
}
