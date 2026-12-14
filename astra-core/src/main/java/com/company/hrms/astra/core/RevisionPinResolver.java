package com.company.hrms.astra.core;

import com.company.hrms.astra.ledger.LedgerSnapshot;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.protocol.ModelPin;
import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.spi.model.ModelProviderCatalog;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import static com.company.hrms.astra.protocol.EventTypes.TURN_REVISION_PIN;
import static com.company.hrms.astra.protocol.EventTypes.TURN_START;

/** 从共享目录解析回合版本。新回合查生效指针，运行和挂起回合按精确版本读取。 */
public final class RevisionPinResolver {
    private final AgentRevisionSource source;

    public RevisionPinResolver() {
        this(new InMemoryRevisions());
    }

    public RevisionPinResolver(AgentRevisionSource source) {
        this.source = Objects.requireNonNull(source);
    }

    public void publish(AgentRevision revision) {
        inMemory().publish(revision);
    }

    public void activate(AgentRevision.Key key) {
        inMemory().activate(key);
    }

    public AgentRevision resolve(String agentId, LedgerSnapshot snapshot) {
        var state = snapshot.state();
        var pinned = state.openTurn() == null ? state.parkedTurn() : state.openTurn();
        // 已锁定版本缺失时不能改用生效指针，否则工具参数和审批快照可能失配。
        return (pinned == null ? source.activeRevision(agentId)
                : source.findRevision(new AgentRevision.Key(agentId, pinned.agentRevision())))
                .orElseThrow(RevisionPinResolver::missing);
    }

    void start(String agentId, SessionJournal.Batch batch) {
        start(agentId, batch, null, null);
    }

    void start(String agentId, SessionJournal.Batch batch, ModelProviderCatalog.Provider selected, String requested) {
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
        // 只在新回合解析一次档位，保留 Agent 原有工具、预算与发布快照。
        var model = selected == null
                ? new ModelPin(null, revision.model().name(), revision.model().streaming())
                : new ModelPin(selected.providerId(), selected.model(), selected.streamingEnabled());
        var start = model.fields().put("turn", turn).put("agentRevision", version).put("trigger", "user-prompt");
        if (requested != null && !requested.equals(model.modelProvider())) {
            start.put("requestedModelProvider", requested).put("modelFallback", true);
        }
        batch.add(TURN_START, start);
        batch.add(TURN_REVISION_PIN, pin);
    }

    private InMemoryRevisions inMemory() {
        if (source instanceof InMemoryRevisions revisions) {
            return revisions;
        }
        throw new AstraException(ErrorCode.E_RELATION, "请通过持久化版本目录发布或切换修订");
    }

    private static AstraException missing() {
        return new AstraException(ErrorCode.E_SEAM_MISSING, "锁定的 Agent 版本不可用");
    }

    private static final class InMemoryRevisions implements AgentRevisionSource {
        private final Map<AgentRevision.Key, AgentRevision> revisions = new HashMap<>();
        private final Map<String, AgentRevision.Key> active = new HashMap<>();

        synchronized void publish(AgentRevision revision) {
            SpiChecks.require(revisions.putIfAbsent(revision.key(), revision) == null, "agentRevision.alreadyPublished");
            active.put(revision.key().agentId(), revision.key());
        }

        synchronized void activate(AgentRevision.Key key) {
            findRevision(key).orElseThrow(RevisionPinResolver::missing);
            active.put(key.agentId(), key);
        }

        @Override
        public synchronized Optional<AgentRevision> activeRevision(String agentId) {
            return findRevision(active.get(agentId));
        }

        @Override
        public synchronized Optional<AgentRevision> findRevision(AgentRevision.Key key) {
            return Optional.ofNullable(revisions.get(key));
        }
    }
}
