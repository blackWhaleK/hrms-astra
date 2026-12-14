package com.company.hrms.astra.server.runtime;

import com.company.hrms.astra.core.ApprovalRouter;
import com.company.hrms.astra.core.RevisionPinResolver;
import com.company.hrms.astra.core.SessionRuntime;
import com.company.hrms.astra.ledger.EventStore;
import com.company.hrms.astra.protocol.Aes256Gcm;
import com.company.hrms.astra.server.identity.IdentityDirectory.Identity;
import com.company.hrms.astra.server.stream.StreamTextNotifications;
import com.company.hrms.astra.spi.hrms.HrmsGateway;
import com.company.hrms.astra.spi.model.ModelAdapter;
import com.company.hrms.astra.spi.model.ModelProviderCatalog;
import com.company.hrms.astra.store.db.DbContentBlobStore;
import com.company.hrms.astra.store.db.DbEventStore;
import com.company.hrms.astra.store.db.WriterLease;
import com.company.hrms.astra.store.db.mapper.SessionMapper.Summary;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.time.Clock;

/** 将 GaussDB 账本和正文广播接入内核，同一副本的命令与驱动共享预演锁。 */
@Component
public final class SessionRuntimeFactory {
    private final SessionRuntime.Services ports;
    private final DbEventStore store;
    private final StreamTextNotifications textNotifications;

    public SessionRuntimeFactory(DbEventStore store, RevisionPinResolver versions, DbContentBlobStore blobs,
                                 ModelAdapter model, HrmsGateway gateway, Aes256Gcm cipher, StreamTextNotifications textNotifications,
                                 ApprovalRouter approvals, ObjectProvider<ModelProviderCatalog> providers) {
        ports = new SessionRuntime.Services(store, versions, blobs, model, providers.getIfAvailable(), gateway,
                approvals, cipher, Clock.systemUTC());
        this.store = store;
        this.textNotifications = textNotifications;
    }

    public SessionRuntime commands(Summary session, Identity identity) {
        return open(session, identity, ports.store());
    }

    SessionRuntime leased(Summary session, Identity identity, WriterLease lease) {
        return open(session, identity, store.withLease(lease));
    }

    private SessionRuntime open(Summary session, Identity identity, EventStore store) {
        var sessionKey = session.sessionKey();
        var settings = new SessionRuntime.Session(sessionKey, session.agentId(), identity.actor(), identity.scope());
        return new SessionRuntime(settings, new SessionRuntime.Services(store, ports.revisions(),
                ports.blobs(), ports.model(), ports.providers(), ports.hrms(), ports.approvals(), ports.cipher(), ports.clock()),
                (seq, chunks) -> textNotifications.publish(sessionKey, seq, chunks));
    }

}
