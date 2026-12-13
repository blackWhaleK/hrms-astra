package com.company.hrms.astra.store.db;

import com.company.hrms.astra.ledger.StoredEvent;
import com.company.hrms.astra.protocol.Event;
import com.company.hrms.astra.protocol.EventTypes;
import com.company.hrms.astra.store.db.mapper.EventMapper;
import com.company.hrms.astra.store.db.mapper.InboxCommandMapper;

import java.util.List;

final class DbEventRows {
    private final EventMapper events;
    private final InboxCommandMapper inbox;

    DbEventRows(EventMapper events, InboxCommandMapper inbox) {
        this.events = events;
        this.inbox = inbox;
    }

    List<StoredEvent> load(String sessionKey) {
        return DbValues.executeMapper(() -> events.load(sessionKey)).stream()
                .map(EventMapper.EventRow::toStoredEvent)
                .toList();
    }

    void append(StoredEvent row) {
        DbValues.executeMapper(() -> events.insert(row));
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
        DbValues.require(inserted == 1, "客户端命令已被接受");
    }
}
