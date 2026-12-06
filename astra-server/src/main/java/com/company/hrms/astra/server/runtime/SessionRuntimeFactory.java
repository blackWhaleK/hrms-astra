package com.company.hrms.astra.server.runtime;

import com.company.hrms.astra.core.ApprovalRouter;
import com.company.hrms.astra.core.RevisionPinResolver;
import com.company.hrms.astra.core.SessionRuntime;
import com.company.hrms.astra.ledger.EventStore;
import com.company.hrms.astra.ledger.LedgerSnapshot;
import com.company.hrms.astra.protocol.Aes256Gcm;
import com.company.hrms.astra.server.identity.IdentityDirectory.Identity;
import com.company.hrms.astra.server.stream.SessionUpdates;
import com.company.hrms.astra.spi.hrms.HrmsGateway;
import com.company.hrms.astra.spi.model.ModelAdapter;
import com.company.hrms.astra.store.pg.PgContentBlobStore;
import com.company.hrms.astra.store.pg.PgEventStore;
import com.company.hrms.astra.store.pg.WriterLease;
import com.company.hrms.astra.store.pg.mapper.SessionMapper.Summary;
import org.springframework.stereotype.Component;

import java.time.Clock;

/** 将 PG 和本地发布端口接入内核。控制命令和租约推进在 JVM 内共享同一预演锁。 */
@Component
public final class SessionRuntimeFactory {
    private final SessionRuntime.Services ports;
    private final SessionUpdates updates;

    public SessionRuntimeFactory(PgEventStore store, RevisionPinResolver versions, PgContentBlobStore blobs,
                                 ModelAdapter model, HrmsGateway gateway, Aes256Gcm cipher, SessionUpdates updates,
                                 ApprovalRouter approvals) {
        ports = new SessionRuntime.Services(store, versions, blobs, model, gateway,
                approvals, cipher, Clock.systemUTC());
        this.updates = updates;
    }

    public SessionRuntime commands(Summary session, Identity identity) {
        return open(session, identity, ports.store());
    }

    SessionRuntime leased(Summary session, Identity identity, WriterLease lease) {
        var store = (PgEventStore) ports.store();
        return open(session, identity, store.withLease(lease));
    }

    private SessionRuntime open(Summary session, Identity identity, EventStore store) {
        var sessionKey = session.sessionKey();
        var settings = new SessionRuntime.Session(sessionKey, session.agentId(), identity.actor(), identity.scope(),
                text -> updates.publish(new SessionUpdates.Text(sessionKey, text)));
        return new SessionRuntime(settings, new SessionRuntime.Services(new PublishingStore(store), ports.revisions(),
                ports.blobs(), ports.model(), ports.hrms(), ports.approvals(), ports.cipher(), ports.clock()));
    }

    private final class PublishingStore implements EventStore {
        private final EventStore delegate;

        private PublishingStore(EventStore delegate) {
            this.delegate = delegate;
        }

        @Override public EventStore writingCoordinator() { return ports.store(); }
        @Override public LedgerSnapshot load(String sessionKey) { return delegate.load(sessionKey); }

        @Override
        public LedgerSnapshot append(AppendBatch batch) {
            var committed = delegate.append(batch);
            updates.publish(new SessionUpdates.Committed(batch.sessionKey()));
            return committed;
        }
    }
}
