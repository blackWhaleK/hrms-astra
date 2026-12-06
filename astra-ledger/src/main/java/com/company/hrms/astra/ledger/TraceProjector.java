package com.company.hrms.astra.ledger;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.company.hrms.astra.protocol.EventTypes.*;

/** 以账本与已提供的内容快照为输入，纯函数生成可审计请求时间线。 */
public final class TraceProjector {

    private TraceProjector() {
    }

    public static Trace project(LedgerSnapshot snapshot, Map<String, ContentBlob> blobs) {
        String sessionKey = snapshot.state().sessionKey();
        try {
            LedgerHead head = LedgerIntegrityVerifier.verify(sessionKey, snapshot.events(), snapshot.head());
            var entries = entries(sessionKey, snapshot.events(), blobs);
            return new Trace(sessionKey, Trace.IntegrityStatus.VERIFIED, null, head, entries);
        } catch (AstraException failure) {
            if (failure.code() != ErrorCode.E_LEDGER_INTEGRITY) {
                throw failure;
            }
            // 不把受损链或受损内容中的业务字段送到审计视图。
            Long seq = failure.detail().get("seq") instanceof Number number ? number.longValue() : null;
            return new Trace(sessionKey, Trace.IntegrityStatus.FAILED, seq, null, List.of());
        }
    }

    private static List<Trace.Entry> entries(String sessionKey, List<StoredEvent> rows, Map<String, ContentBlob> blobs) {
        var entries = new ArrayList<Trace.Entry>();
        LedgerState state = LedgerState.empty(sessionKey);
        for (StoredEvent row : rows) {
            var previous = state;
            var event = row.event();
            state = Reducer.reduce(previous, event);
            var link = new Trace.EventLink(event.seq(), event.at(), event.type(), event.origin(), event.trust(),
                    event.sourceEventSeqs(), row.integrity());
            Trace.RequestHeader request = REQUEST_HEADER.equals(event.type()) && !row.hasEncryptedDetails()
                    ? TraceRequests.project(event, blobs) : null;
            entries.add(new Trace.Entry(link, context(previous, state, row), request));
        }
        return entries;
    }

    private static Trace.Context context(LedgerState previous, LedgerState state, StoredEvent row) {
        var event = row.event();
        LedgerState position = TURN_END.equals(event.type()) || STEP_END.equals(event.type()) ? previous : state;
        var turn = position.openTurn();
        if (turn == null && DECISION_STATE.equals(event.type())) {
            turn = position.parkedTurn();
        }
        Integer turnNo = turn == null ? null : turn.number();
        Integer stepNo = turn == null || turn.lastStep() == 0 ? null : turn.lastStep();
        Integer revision = turn == null ? null : turn.agentRevision();
        var data = event.data();
        String toolUseId = data.path(LedgerFields.TOOL_USE_ID).textValue();
        String decisionId = row.hasEncryptedDetails() ? null : data.path(LedgerFields.DECISION_ID).textValue();
        return new Trace.Context(turnNo, stepNo, revision, state.taint(), toolUseId, decisionId);
    }
}
