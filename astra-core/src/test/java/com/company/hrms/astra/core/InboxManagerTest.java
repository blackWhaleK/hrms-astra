package com.company.hrms.astra.core;

import com.company.hrms.astra.protocol.OpState;
import org.junit.jupiter.api.Test;

import static com.company.hrms.astra.protocol.EventTypes.*;
import static com.company.hrms.astra.spi.loop.LoopContext.InputBoundary.*;
import static org.assertj.core.api.Assertions.assertThat;

class InboxManagerTest {
    @Test
    void deduplicatesEvenAfterClaimAndKeepsSteeringOutsideAnOpenBatch() {
        var journal = RevisionPinResolverTest.journal();
        var inbox = new InboxManager(journal);
        var prompt = new InboxManager.Command("client", "1", InboxManager.Kind.PROMPT, "请查资料");
        var steer = new InboxManager.Command("client", "2", InboxManager.Kind.STEER, "请只查本月");
        var followUp = new InboxManager.Command("client", "3", InboxManager.Kind.FOLLOW_UP, "还有下月");
        assertThat(inbox.enqueue(prompt)).isTrue();
        assertThat(inbox.enqueue(prompt)).isFalse();
        assertThat(inbox.enqueue(steer)).isTrue();
        assertThat(inbox.enqueue(followUp)).isTrue();
        var revisions = new RevisionPinResolver();
        revisions.publish(RevisionPinResolverTest.revision(3));
        journal.update(batch -> {
            assertThat(InboxManager.claim(batch, NEXT_TURN)).contains(prompt);
            revisions.start("hr", batch);
            batch.add(STEP_START, CoreJson.object().put("step", 1));
            assertThat(InboxManager.claim(batch, NEXT_STEP)).isEmpty();
            batch.add(TOOL_CALL, CoreJson.object().put("toolUseId", "call").put("toolName", "query"));
            ProgramCounter.mark(batch, OpState.PhaseKind.TOOLS);
            return null;
        });
        assertThat(journal.update(batch -> InboxManager.claim(batch, NEXT_STEP).isPresent()).booleanValue()).isFalse();
        assertThat(inbox.enqueue(prompt)).isFalse();
        journal.update(batch -> {
            batch.add(TOOL_RESULT, CoreJson.object().put("toolUseId", "call"));
            batch.add(STEP_END, CoreJson.object().put("step", 1));
            assertThat(InboxManager.claim(batch, NEXT_STEP)).contains(steer);
            assertThat(InboxManager.claim(batch, NEXT_STEP)).isEmpty();
            ProgramCounter.mark(batch, OpState.PhaseKind.CHECKPOINT);
            return null;
        });
        var messages = journal.load().events().stream().filter(row -> row.event().type().equals(USER_MESSAGE))
                .map(row -> row.event().data().path("text").asText()).toList();
        assertThat(messages).containsExactly("请查资料", "请只查本月");
    }
}
