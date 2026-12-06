package com.company.hrms.astra.ledger;

import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.protocol.Event;
import com.company.hrms.astra.protocol.EventTypes;
import com.company.hrms.astra.protocol.Origin;
import com.company.hrms.astra.protocol.Trust;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.List;

final class LedgerTestEvents {
    static final String KEY = "session_01";
    static final Actor ACTOR = new Actor("RL000001", "员工", null, null, List.of("EMPLOYEE"));

    private LedgerTestEvents() {
    }

    static ObjectNode json() {
        return JsonNodeFactory.instance.objectNode();
    }

    static Event event(long seq, String type, JsonNode data) {
        return new Event(KEY, seq, type, Event.MAIN_LANE, Origin.SYSTEM, Trust.TRUSTED,
                null, null, List.of(), false, data, null, ACTOR, Instant.EPOCH.plusSeconds(seq));
    }

    static Event register(Event event, RegisterCell.Key key) {
        return new Event(event.sessionKey(), event.seq(), event.type(), event.lane(), event.origin(), event.trust(),
                key.register(), key.registerKey(), event.sourceEventSeqs(), event.ignorable(), event.data(),
                event.uiDetails(), event.actor(), event.at());
    }

    static LedgerState fold(Event... events) {
        LedgerState state = LedgerState.empty(KEY);
        for (Event event : events) {
            state = Reducer.reduce(state, event);
        }
        return state;
    }

    static Event start() {
        return event(1, EventTypes.SESSION_START, json());
    }

    static Event turn() {
        return event(2, EventTypes.TURN_START, json().put("turn", 1).put("agentRevision", 3));
    }

    static Event step() {
        return event(3, EventTypes.STEP_START, json().put("step", 1));
    }

    static Event call(long seq) {
        return event(seq, EventTypes.TOOL_CALL, json().put("toolUseId", "call_1").put("toolName", "hr_leave_apply"));
    }
}
