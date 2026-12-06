package com.company.hrms.astra.ledger;

import java.util.List;
import java.util.Map;

/** 一次一致性读取获得的事件流、链头及折叠快照。 */
public record LedgerSnapshot(LedgerState state, LedgerHead head, List<StoredEvent> events) {

    public LedgerSnapshot {
        events = List.copyOf(events);
    }

    public static LedgerSnapshot empty(String sessionKey) {
        return new LedgerSnapshot(LedgerState.empty(sessionKey), LedgerHead.empty(), List.of());
    }

    public static LedgerSnapshot restore(String sessionKey, LedgerHead expectedHead, List<StoredEvent> events,
                                         Map<RegisterCell.Key, RegisterCell> registers) {
        LedgerHead head = LedgerIntegrityVerifier.verify(sessionKey, events, expectedHead);
        LedgerState state = LedgerState.empty(sessionKey);
        for (StoredEvent row : events) {
            state = Reducer.reduce(state, row.event());
        }
        LedgerFields.require(state.registers().equals(registers), "持久化寄存器与账本重放不一致");
        OpStateVerifier.verifyOpCells(state);
        return new LedgerSnapshot(state, head, events);
    }
}
