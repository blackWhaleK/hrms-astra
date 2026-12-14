package com.company.hrms.astra.ledger;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.protocol.Event;
import com.company.hrms.astra.protocol.Trust;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.company.hrms.astra.ledger.LedgerTestEvents.*;
import static com.company.hrms.astra.protocol.EventTypes.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReducerTest {

    @Test
    void enforcesSequenceFirstEventAndUnknownEventHandling() {
        var empty = LedgerState.empty(KEY);
        assertRelation(() -> Reducer.reduce(empty, event(1, USER_MESSAGE, json())));
        var previous = fold(start());
        assertRelation(() -> Reducer.reduce(previous, start()));
        assertRelation(() -> Reducer.reduce(previous, event(2, SESSION_START, json())));
        assertRelation(() -> Reducer.reduce(previous, event(3, USER_MESSAGE, json())));
        assertThatThrownBy(() -> Reducer.reduce(previous, event(2, "plugin/new", json())))
                .isInstanceOfSatisfying(AstraException.class, error ->
                        assertThat(error.code()).isEqualTo(ErrorCode.E_UNKNOWN_EVENT));

        Event raw = event(2, "plugin/new", json());
        Event unknown = new Event(KEY, raw.seq(), raw.type(), raw.lane(), raw.origin(), Trust.UNTRUSTED,
                "inbox", "main", List.of(1L), true, raw.data(), null, raw.actor(), raw.at());
        LedgerState next = Reducer.reduce(previous, unknown);
        assertThat(next.lastSeq()).isEqualTo(2);
        assertThat(next.registers()).isEmpty();
        assertThat(next.taint()).isTrue();
        assertThat(Reducer.reduce(next, event(3, USER_MESSAGE, json())).taint()).isTrue();
        assertThat(previous.taint()).isFalse();
    }

    @Test
    void keepsTurnAndStepPairsAndRejectsModelRequestsDuringToolBatch() {
        var opened = fold(start(), turn(), step(), call(4));

        assertRelation(() -> Reducer.reduce(opened, event(5, TURN_END, json().put("turn", 1))));
        assertRelation(() -> Reducer.reduce(opened, event(5, STEP_START, json().put("step", 2))));
        assertRelation(() -> Reducer.reduce(opened, event(5, STEP_END, json().put("step", 1))));
        assertRelation(() -> Reducer.reduce(opened, event(5, USER_MESSAGE, json())));
        assertRelation(() -> Reducer.reduce(opened, event(5, REQUEST_HEADER, json().put("agentRevision", 3))));
        assertRelation(() -> Reducer.reduce(opened, call(5)));

        LedgerState done = Reducer.reduce(opened, event(5, TOOL_RESULT, json().put("toolUseId", "call_1")));
        assertRelation(() -> Reducer.reduce(done, event(6, REQUEST_HEADER, json().put("agentRevision", 4))));
        LedgerState closed = Reducer.reduce(done, event(6, STEP_END, json().put("step", 1)));
        closed = Reducer.reduce(closed, event(7, TURN_END, json().put("turn", 1)));
        assertThat(closed.openTurn()).isNull();
        assertThat(opened.openTurn().openStep().calls().get("call_1").completed()).isFalse();
        assertThatThrownBy(() -> opened.openTurn().openStep().calls().clear())
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void rejectsIncompleteOrContradictoryFallbackAuditFields() {
        var state = fold(start());
        var data = json().put("turn", 1).put("agentRevision", 1).put("trigger", "user-prompt")
                .put("model", "chat").put("modelProvider", "deepseek").put("streamingEnabled", true)
                .put("modelFallback", true);
        assertRelation(() -> Reducer.reduce(state, event(2, TURN_START, data)));
        data.put("requestedModelProvider", "deepseek");
        assertRelation(() -> Reducer.reduce(state, event(2, TURN_START, data)));
        data.put("requestedModelProvider", "intranet").put("modelFallback", "true");
        assertRelation(() -> Reducer.reduce(state, event(2, TURN_START, data)));
    }

    @Test
    void requiresIntentBeforeSettlementAndToolResultAndRejectsWrongCause() {
        var opened = fold(start(), turn(), step(), call(4));
        var payload = json().put("effectId", "effect_1").put("toolUseId", "call_1");
        Event unexpected = event(5, EFFECT_SETTLED, payload);
        assertRelation(() -> Reducer.reduce(opened, unexpected));

        LedgerState withIntent = Reducer.reduce(opened, event(5, EFFECT_INTENT, payload));
        assertRelation(() -> Reducer.reduce(withIntent, event(6, TOOL_RESULT, json().put("toolUseId", "call_1"))));
        assertRelation(() -> Reducer.reduce(withIntent, event(6, EFFECT_INTENT, payload)));
        assertRelation(() -> Reducer.reduce(withIntent, withSource(event(6, EFFECT_SETTLED, payload), 4)));

        var settled = Reducer.reduce(withIntent, withSource(event(6, EFFECT_SETTLED, payload), 5));
        assertRelation(() -> Reducer.reduce(settled, event(7, EFFECT_SETTLED, payload)));
        assertThat(settled.effects().get("effect_1").settledSeq()).isEqualTo(6);
        assertThat(withIntent.effects().get("effect_1").settled()).isFalse();
    }

    @Test
    void snapshotsRegisterValuesAndRejectsForgedSources() {
        var key = new RegisterCell.Key("inbox", "main");
        var payload = json().put("ready", true);
        LedgerState state = fold(start(), register(event(2, INBOX, payload), key));
        payload.removeAll();
        ((ObjectNode) state.registers().get(key).value()).removeAll();

        assertThat(state.registers().get(key).value().path("ready").booleanValue()).isTrue();
        assertRelation(() -> Reducer.reduce(state, withSource(event(3, USER_MESSAGE, json()), 3)));
    }

    private static Event withSource(Event event, long source) {
        return new Event(event.sessionKey(), event.seq(), event.type(), event.lane(), event.origin(),
                event.trust(), null, null, List.of(source), event.ignorable(), event.data(), null, event.actor(), event.at());
    }

    static void assertRelation(Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(AstraException.class,
                error -> assertThat(error.code()).isEqualTo(ErrorCode.E_RELATION));
    }
}
