package com.company.hrms.astra.store.db;

import com.company.hrms.astra.ledger.DecisionSnapshot;
import com.company.hrms.astra.ledger.LedgerState;
import com.company.hrms.astra.store.db.mapper.DecisionIndexMapper;

final class DbDecisionRows {
    private final DecisionIndexMapper mapper;
    private final DbReconciliationAudit audit;

    DbDecisionRows(DecisionIndexMapper mapper, DbReconciliationAudit audit) {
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
            int updated = prior == null ? mapper.insert(decision) : mapper.advance(decision);
            DbValues.require(updated == 1, "审批投影冲突或修订已前移");
            if (decision.request().kind() == DecisionSnapshot.Kind.UNKNOWN_OUTCOME && decision.answer() != null) {
                audit.write(previous, next, decision);
            }
            // 本人提问只需会话事件和唤醒，不能触发审批组待办广播。
            approvalsChanged |= decision.request().kind() != DecisionSnapshot.Kind.USER_QUESTION;
        }
        return approvalsChanged;
    }
}
