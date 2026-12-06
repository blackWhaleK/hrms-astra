package com.company.hrms.astra.ledger;

import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.protocol.Event;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.company.hrms.astra.ledger.LedgerTestEvents.*;
import static com.company.hrms.astra.ledger.ReducerTest.assertRelation;
import static com.company.hrms.astra.protocol.EventTypes.*;
import static org.assertj.core.api.Assertions.assertThat;

class DecisionReducerTest {

    private static final RegisterCell.Key DECISION_KEY = new RegisterCell.Key(DECISION_STATE, "dec_1");
    private static final Actor APPROVER = new Actor("RL000002", "审批人", null, null, List.of());

    @Test
    void enforcesContinuousRevisionsAndSingleConsumption() {
        var waiting = DecisionReducer.reduce(null, decision(5, 1, "PENDING"));
        assertRelation(() -> DecisionReducer.reduce(null, decision(5, 2, "APPROVED")));
        assertRelation(() -> DecisionReducer.reduce(waiting, decision(6, 3, "APPROVED")));
        var approved = DecisionReducer.reduce(waiting, decision(6, 2, "APPROVED"));
        var consumed = DecisionReducer.reduce(approved, decision(7, 3, "CONSUMED"));

        assertThat(consumed.status()).isEqualTo(DecisionSnapshot.Status.CONSUMED);
        assertThat(consumed.answer()).isEqualTo(approved.answer());
        assertThat(waiting.answer()).isNull();
        assertRelation(() -> DecisionReducer.reduce(consumed, decision(8, 4, "CONSUMED")));
        for (String terminal : List.of("REJECTED", "EXPIRED")) {
            var closed = DecisionReducer.reduce(waiting, decision(6, 2, terminal));
            assertRelation(() -> DecisionReducer.reduce(closed, decision(7, 3, "APPROVED")));
        }
    }

    @Test
    void onlyUnknownOutcomesCanBeAnsweredAfterExpiryAndCannotBeConsumed() {
        var pending = DecisionReducer.reduce(null, unknownDecision(5, 1, "PENDING"));
        var expired = DecisionReducer.reduce(pending, unknownDecision(6, 2, "EXPIRED"));
        var approved = DecisionReducer.reduce(expired, unknownDecision(7, 3, "APPROVED"));
        var rejected = DecisionReducer.reduce(expired, unknownDecision(7, 3, "REJECTED"));
        assertThat(approved.status()).isEqualTo(DecisionSnapshot.Status.APPROVED);
        assertThat(rejected.status()).isEqualTo(DecisionSnapshot.Status.REJECTED);
        assertRelation(() -> DecisionReducer.reduce(approved, unknownDecision(8, 4, "CONSUMED")));
        assertRelation(() -> DecisionReducer.reduce(rejected, unknownDecision(8, 4, "APPROVED")));
    }

    private static Event unknownDecision(long seq, int revision, String status) {
        var event = decision(seq, revision, status);
        return copy(event, ((ObjectNode) event.data()).put("kind", "UNKNOWN_OUTCOME"), event.actor());
    }

    @Test
    void rejectsMutatingInitialRequestAndSelfApproval() {
        var waiting = DecisionReducer.reduce(null, decision(5, 1, "PENDING"));
        var next = decision(6, 2, "APPROVED");
        ObjectNode changed = (ObjectNode) next.data();
        for (String field : List.of("groupId", "toolUseId", "requester_rlzy_id", "summary", "pinnedAgentRevision")) {
            var forged = changed.deepCopy().put(field, "changed");
            assertRelation(() -> DecisionReducer.reduce(waiting, copy(next, forged, APPROVER)));
        }
        ObjectNode forgedArgs = changed.deepCopy().set("argsPreview", json().put("days", 10));
        assertRelation(() -> DecisionReducer.reduce(waiting, copy(next, forgedArgs, APPROVER)));
        assertRelation(() -> DecisionReducer.reduce(waiting,
                copy(next, changed.put("answered_by_rlzy_id", ACTOR.rlzyId()), ACTOR)));
    }

    @Test
    void resumesParkedTurnWithOriginalVersionAndConsumesBeforeEffect() {
        LedgerState parked = fold(start(), turn(), step(), call(4), decision(5, 1, "PENDING"),
                event(6, STEP_END, json().put("step", 1).put("reason", "parked")),
                event(7, TURN_END, json().put("turn", 1).put("reason", "parked")));
        assertThat(parked.openTurn()).isNull();
        assertThat(parked.parkedTurn().agentRevision()).isEqualTo(3);
        assertRelation(() -> Reducer.reduce(parked, resume(8, 3)));

        LedgerState approved = Reducer.reduce(parked, decision(8, 2, "APPROVED"));
        assertRelation(() -> Reducer.reduce(approved, resume(9, 4)));
        LedgerState resumed = Reducer.reduce(Reducer.reduce(approved, resume(9, 3)),
                event(10, STEP_START, json().put("step", 1)));
        var effect = json().put("effectId", "effect_1").put("toolUseId", "call_1");
        assertRelation(() -> Reducer.reduce(resumed, event(11, EFFECT_INTENT, effect)));
        LedgerState consumed = Reducer.reduce(resumed, decision(11, 3, "CONSUMED"));
        LedgerState running = Reducer.reduce(consumed, event(12, EFFECT_INTENT, effect));
        assertThat(running.openTurn().agentRevision()).isEqualTo(3);
        assertThat(running.openTurn().openStep().calls()).containsKey("call_1");
        var settled = Reducer.reduce(running, event(13, EFFECT_SETTLED, effect));
        assertRelation(() -> Reducer.reduce(settled, event(14, EFFECT_INTENT,
                effect.deepCopy().put("effectId", "other_key"))));
    }

    @Test
    void refusesToReopenSuspendedStepsBeforeTurnResume() {
        LedgerState suspended = fold(start(), turn(), step(), call(4), decision(5, 1, "PENDING"),
                event(6, STEP_END, json().put("step", 1).put("reason", "parked")));
        assertRelation(() -> Reducer.reduce(suspended, event(7, STEP_START, json().put("step", 1))));
    }

    static Event decision(long seq, int revision, String status) {
        var request = json().put("decisionId", "dec_1").put("turn", 1).put("pinnedAgentRevision", 3)
                .put("kind", "TOOL_APPROVAL").put("groupId", "group_1").put("requester_rlzy_id", ACTOR.rlzyId())
                .put("requesterName", ACTOR.name()).put("agentId", "hr-self-service").put("toolName", "hr_leave_apply")
                .put("toolUseId", "call_1").put("summary", "申请休假").put("forbidSelfApproval", true)
                .put("createdAt", "2026-12-05T00:00:00Z").put("expiresAt", "2026-12-06T00:00:00Z")
                .put("status", status).put("revision", revision);
        request.putObject("argsPreview").put("days", 1);
        boolean answered = List.of("APPROVED", "REJECTED", "CONSUMED").contains(status);
        if (answered) {
            request.put("answered_by_rlzy_id", APPROVER.rlzyId()).put("answeredByName", APPROVER.name())
                    .put("answeredAt", "2026-12-05T00:01:00Z");
        }
        return copy(register(event(seq, DECISION_STATE, request), DECISION_KEY), request, answered ? APPROVER : ACTOR);
    }

    @Test
    void rejectsMissingPreviewWhenConstructingTheSnapshotDirectly() {
        var request = DecisionReducer.reduce(null, decision(5, 1, "PENDING")).request();
        assertRelation(() -> new DecisionSnapshot.Request(request.decisionId(), request.sessionKey(), request.turn(),
                request.pinnedAgentRevision(), request.kind(), request.groupId(), request.requesterRlzyId(),
                request.requesterName(), request.requesterDeptName(), request.agentId(), request.toolName(),
                request.toolUseId(), request.summary(), null, request.forbidSelfApproval(), request.expiresAt(),
                request.createdAt()));
    }

    private static Event resume(long seq, int revision) {
        return event(seq, TURN_START, json().put("turn", 1).put("agentRevision", revision)
                .put("trigger", "approval-resume"));
    }

    private static Event copy(Event event, ObjectNode data, Actor actor) {
        return new Event(event.sessionKey(), event.seq(), event.type(), event.lane(), event.origin(), event.trust(),
                event.register(), event.registerKey(), event.sourceEventSeqs(), event.ignorable(), data, null,
                actor, event.at());
    }
}
