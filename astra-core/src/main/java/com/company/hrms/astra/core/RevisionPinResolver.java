package com.company.hrms.astra.core;

import com.company.hrms.astra.ledger.LedgerSnapshot;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.spi.SpiChecks;

import java.util.HashMap;
import java.util.Map;

import static com.company.hrms.astra.protocol.EventTypes.TURN_REVISION_PIN;
import static com.company.hrms.astra.protocol.EventTypes.TURN_START;

/** 线程安全的内存版本目录。当前指针可以变更，已发布的历史快照保持可读。 */
public final class RevisionPinResolver {
    private final Map<AgentRevision.Key, AgentRevision> revisions = new HashMap<>();
    private final Map<String, AgentRevision.Key> active = new HashMap<>();

    public synchronized void publish(AgentRevision revision) {
        SpiChecks.require(revisions.putIfAbsent(revision.key(), revision) == null, "agentRevision.alreadyPublished");
        active.put(revision.key().agentId(), revision.key());
    }

    public synchronized void activate(AgentRevision.Key key) {
        lookup(key);
        active.put(key.agentId(), key);
    }

    public synchronized AgentRevision resolve(String agentId, LedgerSnapshot snapshot) {
        var state = snapshot.state();
        var pinned = state.openTurn() == null ? state.parkedTurn() : state.openTurn();
        return lookup(pinned == null ? active.get(agentId) : new AgentRevision.Key(agentId, pinned.agentRevision()));
    }

    AgentRevision start(String agentId, SessionJournal.Batch batch) {
        var revision = resolve(agentId, batch.prior());
        int turn = batch.state().lastTurn() + 1;
        int version = revision.key().revision();
        var pin = CoreJson.object().put("agentId", agentId).put("turn", turn).put("toRevision", version);
        var history = batch.prior().events();
        for (int index = history.size() - 1; index >= 0; index--) {
            var previous = history.get(index).event();
            if (TURN_REVISION_PIN.equals(previous.type())) {
                int from = previous.data().path("toRevision").asInt();
                if (from != version) {
                    pin.put("fromRevision", from);
                }
                break;
            }
        }
        batch.add(TURN_START, CoreJson.object().put("turn", turn).put("agentRevision", version)
                .put("trigger", "user-prompt"));
        batch.add(TURN_REVISION_PIN, pin);
        return revision;
    }

    private AgentRevision lookup(AgentRevision.Key key) {
        var revision = revisions.get(key);
        if (revision == null) {
            throw new AstraException(ErrorCode.E_SEAM_MISSING, "锁定的 Agent 版本不可用");
        }
        return revision;
    }
}
