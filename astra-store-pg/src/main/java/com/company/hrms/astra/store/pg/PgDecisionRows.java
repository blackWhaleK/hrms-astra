package com.company.hrms.astra.store.pg;

import com.company.hrms.astra.ledger.LedgerState;
import com.company.hrms.astra.store.pg.mapper.DecisionIndexMapper;

final class PgDecisionRows {
    private final DecisionIndexMapper mapper;

    PgDecisionRows(DecisionIndexMapper mapper) {
        this.mapper = mapper;
    }

    void sync(LedgerState previous, LedgerState next) {
        next.decisions().forEach((id, decision) -> {
            if (!decision.equals(previous.decisions().get(id))) {
                int updated = PgValues.executeMapper(() -> mapper.upsert(decision));
                PgValues.require(updated == 1, "审批投影冲突或修订已前移");
            }
        });
    }
}
