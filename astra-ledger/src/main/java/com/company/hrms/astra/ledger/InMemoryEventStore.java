package com.company.hrms.astra.ledger;

import java.util.ArrayList;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/** 纯内存 EventStore，每个会话独立原子提交，读者始终获得不可变快照。 */
public final class InMemoryEventStore implements EventStore {

    private final ConcurrentMap<String, LedgerSnapshot> sessions = new ConcurrentHashMap<>();

    @Override
    public LedgerSnapshot load(String sessionKey) {
        LedgerSnapshot empty = LedgerSnapshot.empty(sessionKey);
        return sessions.getOrDefault(sessionKey, empty);
    }

    @Override
    public LedgerSnapshot append(AppendBatch batch) {
        return sessions.compute(batch.sessionKey(), (key, current) -> appendTo(current, batch));
    }

    private static LedgerSnapshot appendTo(LedgerSnapshot current, AppendBatch batch) {
        var previous = current == null ? LedgerSnapshot.empty(batch.sessionKey()) : current;
        var verified = PreparedAppend.prepare(previous.state(), previous.head(), batch);
        var all = new ArrayList<>(previous.events());
        all.addAll(verified.rows());
        return new LedgerSnapshot(verified.state(), verified.head(), all);
    }
}
