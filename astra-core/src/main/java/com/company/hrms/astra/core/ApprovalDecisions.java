package com.company.hrms.astra.core;

import com.company.hrms.astra.ledger.DecisionSnapshot;
import com.company.hrms.astra.ledger.LedgerState;

final class ApprovalDecisions {
    private ApprovalDecisions() {
    }

    static DecisionSnapshot find(LedgerState state, int turn, String toolUseId) {
        for (var decision : state.decisions().values()) {
            var request = decision.request();
            if (request.turn() == turn && request.toolUseId().equals(toolUseId)
                    && request.kind() != DecisionSnapshot.Kind.UNKNOWN_OUTCOME) {
                return decision;
            }
        }
        return null;
    }
}
