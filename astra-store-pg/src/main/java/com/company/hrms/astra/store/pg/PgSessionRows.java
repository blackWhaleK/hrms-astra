package com.company.hrms.astra.store.pg;

import com.company.hrms.astra.ledger.PreparedAppend;
import com.company.hrms.astra.protocol.Event;
import com.company.hrms.astra.protocol.EventTypes;
import com.company.hrms.astra.store.pg.mapper.SessionMapper;
import com.company.hrms.astra.store.pg.mapper.SessionMapper.RunState;
import com.company.hrms.astra.store.pg.mapper.SessionMapper.SessionRow;

import java.time.Instant;
import java.util.Optional;

final class PgSessionRows {
    private static final int NO_PINNED_REVISION = 0;
    private final SessionMapper mapper;

    PgSessionRows(SessionMapper mapper) {
        this.mapper = mapper;
    }

    Optional<SessionRow> load(String sessionKey) {
        return mapper.load(sessionKey);
    }

    Optional<SessionRow> lock(String sessionKey) {
        return mapper.lock(sessionKey);
    }

    void create(Event start) {
        var agent = start.data().path("agentId");
        PgValues.require(EventTypes.SESSION_START.equals(start.type()) && agent.isTextual()
                && !agent.textValue().isBlank(), "PG 会话首事件缺少 agentId");
        mapper.create(start, agent.textValue(), NO_PINNED_REVISION, start.data().path("title").textValue());
    }

    void advance(SessionRow previous, PreparedAppend prepared) {
        var state = prepared.state();
        int revision = previous.lastAgentRevision();
        for (var row : prepared.rows()) {
            if (EventTypes.TURN_START.equals(row.event().type())) {
                revision = row.event().data().path("agentRevision").intValue();
            }
        }

        var latest = prepared.rows().stream().map(row -> row.event().at()).max(Instant::compareTo).orElseThrow();
        var update = new SessionMapper.HeadUpdate(prepared.head(), runState(prepared), revision, latest);
        int updated = mapper.advance(state.sessionKey(), previous.headSeq(), update);
        PgValues.require(updated == 1, "会话链头已变化或会话不可写");
    }

    private static RunState runState(PreparedAppend prepared) {
        if (prepared.state().openTurn() != null) {
            return RunState.RUNNING;
        }
        return prepared.state().parkedTurn() != null ? RunState.PARKED : RunState.IDLE;
    }
}
