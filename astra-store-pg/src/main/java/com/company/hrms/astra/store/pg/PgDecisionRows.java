package com.company.hrms.astra.store.pg;

import com.company.hrms.astra.ledger.DecisionSnapshot;
import com.company.hrms.astra.ledger.LedgerState;
import com.company.hrms.astra.store.pg.mapper.DecisionIndexMapper;

final class PgDecisionRows {
    private final DecisionIndexMapper mapper;
    private final PgReconciliationAudit audit;

    PgDecisionRows(DecisionIndexMapper mapper, PgReconciliationAudit audit) {
        this.mapper = mapper;
        this.audit = audit;
    }

    boolean sync(LedgerState previous, LedgerState next) {
        boolean approvalsChanged = false;
        for (var decision : next.decisions().values()) {
            var prior = previous.decisions().get(decision.request().decisionId());
            if (decision.equals(prior)) {
                continue;
            }
            int updated = PgValues.executeMapper(() -> mapper.upsert(decision));
            PgValues.require(updated == 1, "审批投影冲突或修订已前移");
            if (decision.request().kind() == DecisionSnapshot.Kind.UNKNOWN_OUTCOME && decision.answer() != null) {
                audit.write(previous, next, decision);
            }
            approvalsChanged = true;
        }
        return approvalsChanged;
    }
}
