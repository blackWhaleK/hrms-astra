package com.company.hrms.astra.store.pg;

import com.company.hrms.astra.ledger.EventStore.AppendBatch;
import com.company.hrms.astra.ledger.EventStore.PendingEvent;
import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.protocol.Event;
import com.company.hrms.astra.protocol.EventTypes;
import com.company.hrms.astra.protocol.Origin;
import com.company.hrms.astra.protocol.Trust;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.List;

final class PgTestEvents {
    static final String SESSION = "session_1";
    static final Actor OWNER = new Actor("RL01", "测试员工", "D1", "部门", List.of("EMPLOYEE"));
    static final Instant AT = Instant.parse("2026-12-05T10:20:30.123456789Z");
    static final JsonMapper JSON = new JsonMapper();

    private PgTestEvents() {
    }

    static ObjectNode object() {
        return JSON.createObjectNode();
    }

    static Event start(String key) {
        return event(key, 1, EventTypes.SESSION_START, object().put("agentId", "hr"));
    }

    static Event event(String key, long seq, String type, JsonNode data) {
        return new Event(key, seq, type, Event.MAIN_LANE, Origin.SYSTEM, Trust.TRUSTED,
                null, null, List.of(), false, data, null, OWNER, AT.plusSeconds(seq - 1));
    }

    static Event register(Event event, String name, String key) {
        return new Event(event.sessionKey(), event.seq(), event.type(), event.lane(), event.origin(), event.trust(),
                name, key, event.sourceEventSeqs(), event.ignorable(), event.data(), event.uiDetails(), event.actor(), event.at());
    }

    static AppendBatch batch(String session, long head, PendingEvent... events) {
        return new AppendBatch(session, head, List.of(events));
    }

    static PendingEvent row(Event event) {
        return new PendingEvent(event, null);
    }
}
