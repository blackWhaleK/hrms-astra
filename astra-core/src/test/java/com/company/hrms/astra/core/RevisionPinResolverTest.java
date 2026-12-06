package com.company.hrms.astra.core;

import com.company.hrms.astra.ledger.ContentBlob;
import com.company.hrms.astra.ledger.InMemoryEventStore;
import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.protocol.OpState;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.util.List;

import static com.company.hrms.astra.protocol.EventTypes.TURN_END;
import static org.assertj.core.api.Assertions.assertThat;

class RevisionPinResolverTest {
    @Test
    void pinsUntilTheNextTurnAndKeepsContentAddressedSnapshots() {
        var resolver = new RevisionPinResolver();
        var journal = journal();
        resolver.publish(revision(3));
        open(resolver, journal);
        resolver.publish(revision(4));
        assertThat(resolver.resolve("hr", journal.load()).key().revision()).isEqualTo(3);
        journal.update(batch -> {
            batch.add(TURN_END, CoreJson.object().put("turn", 1));
            return null;
        });
        open(resolver, journal);
        assertThat(resolver.resolve("hr", journal.load()).key().revision()).isEqualTo(4);
        var pin = journal.load().events().get(6).event().data();
        assertThat(pin.path("fromRevision").asInt()).isEqualTo(3);
        assertThat(pin.path("toRevision").asInt()).isEqualTo(4);

        var store = new InMemoryContentBlobStore();
        var blob = new ContentBlob(ContentBlob.Kind.PROMPT_SECTIONS, CoreJson.JSON.createArrayNode().add("safety"));
        assertThat(store.put(blob)).isEqualTo(store.put(blob));
        assertThat(store.find(blob.sha256())).contains(blob);
    }

    static SessionJournal journal() {
        return new SessionJournal(new InMemoryEventStore(), new SessionJournal.Identity("session", "hr",
                new Actor("RL01", "员工", "D", "部门", List.of())), Clock.systemUTC());
    }

    static AgentRevision revision(int version) {
        return new AgentRevision(new AgentRevision.Key("hr", version), new AgentRevision.Model("model", false, 8),
                "助手", new AgentRevision.Catalog(List.of(), List.of(), List.of()));
    }

    private static void open(RevisionPinResolver resolver, SessionJournal journal) {
        journal.update(batch -> {
            resolver.start("hr", batch);
            ProgramCounter.mark(batch, OpState.PhaseKind.CHECKPOINT);
            return null;
        });
    }
}
