package com.company.hrms.astra.store.pg;

import com.company.hrms.astra.ledger.StoredEvent;
import com.company.hrms.astra.protocol.Event;
import com.company.hrms.astra.protocol.EventTypes;
import com.company.hrms.astra.store.pg.mapper.EventMapper;
import com.company.hrms.astra.store.pg.mapper.InboxCommandMapper;

import java.util.List;

final class PgEventRows {
    private final EventMapper events;
    private final InboxCommandMapper inbox;

    PgEventRows(EventMapper events, InboxCommandMapper inbox) {
        this.events = events;
        this.inbox = inbox;
    }

    List<StoredEvent> load(String sessionKey) {
        return PgValues.executeMapper(() -> events.load(sessionKey)).stream()
                .map(EventMapper.EventRow::toStoredEvent)
                .toList();
    }

    void append(StoredEvent row) {
        PgValues.executeMapper(() -> events.insert(row));
        rememberInboxCommand(row.event());
    }

    private void rememberInboxCommand(Event event) {
        if (!EventTypes.INBOX.equals(event.type())) {
            return;
        }
        var data = event.data();
        if (!data.path("pending").asBoolean() || !data.hasNonNull("clientId") || !data.hasNonNull("commandId")) {
            return;
        }
        int inserted = inbox.insert(data.path("clientId").textValue(), data.path("commandId").textValue(),
                event.sessionKey(), event.at());
        PgValues.require(inserted == 1, "客户端命令已被接受");
    }
}
