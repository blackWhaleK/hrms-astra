package com.company.hrms.astra.ledger;

import com.company.hrms.astra.protocol.Event;

import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/** 对账本批次进行纯内存预演，供内存和数据库 EventStore 共用。 */
public record PreparedAppend(LedgerState state, LedgerHead head, List<StoredEvent> rows) {

    public PreparedAppend {
        rows = List.copyOf(rows);
    }

    public static PreparedAppend prepare(LedgerState state, LedgerHead head, EventStore.AppendBatch batch) {
        LedgerFields.require(state.sessionKey().equals(batch.sessionKey()) && batch.expectedSeq() == head.seq()
                && head.seq() == state.lastSeq(), "账本头部已经变化或会话不匹配");
        var nextState = state;
        var nextHead = head;
        var rows = new ArrayList<StoredEvent>();
        for (var pending : batch.events()) {
            Event event = withStoragePrecision(pending.event());
            nextState = Reducer.reduce(nextState, event);
            StoredEvent row = StoredEvent.from(event, pending.detailsEnc(), nextHead);
            rows.add(row);
            nextHead = new LedgerHead(row.event().seq(), row.integrity().digest());
        }
        // 允许业务事件和 op-mark 在同一批次暂时错位，提交时必须可冷恢复。
        OpStateVerifier.verifyOpCells(nextState);
        return new PreparedAppend(nextState, nextHead, rows);
    }

    private static Event withStoragePrecision(Event event) {
        // PostgreSQL 只保留微秒，预演与摘要须使用最终能够原样回读的事件时间。
        var at = event.at().truncatedTo(ChronoUnit.MICROS);
        if (at.equals(event.at())) {
            return event;
        }
        return new Event(event.sessionKey(), event.seq(), event.type(), event.lane(), event.origin(), event.trust(),
                event.register(), event.registerKey(), event.sourceEventSeqs(), event.ignorable(), event.data(),
                event.uiDetails(), event.actor(), at);
    }
}
