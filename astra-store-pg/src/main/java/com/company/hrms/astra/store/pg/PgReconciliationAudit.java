package com.company.hrms.astra.store.pg;

import com.company.hrms.astra.ledger.DecisionSnapshot;
import com.company.hrms.astra.ledger.LedgerState;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.store.pg.mapper.ApprovalMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;

import static com.company.hrms.astra.protocol.EventTypes.UNCERTAIN_EFFECT_FENCE;

final class PgReconciliationAudit {
    private static final String ACTION = "RECONCILE";
    private static final String TARGET_TYPE = "unknown_outcome";
    private final ApprovalMapper mapper;

    PgReconciliationAudit(ApprovalMapper mapper) {
        this.mapper = mapper;
    }

    void write(LedgerState previous, LedgerState next, DecisionSnapshot decision) {
        var request = decision.request();
        for (var entry : previous.registers().entrySet()) {
            if (!UNCERTAIN_EFFECT_FENCE.equals(entry.getKey().register())) {
                continue;
            }
            var before = entry.getValue().value();
            if (!before.path("pending").asBoolean() || !request.decisionId().equals(before.path("decisionId").textValue())) {
                continue;
            }
            var after = next.registers().get(entry.getKey());
            String effectId = before.path("effectId").textValue();
            // 事务内只为本次关闭的围栏记审计，允许列出的固定字段进入审计详情。
            PgValues.require(after != null && effectId != null, "对账缺少对应围栏");
            var closed = after.value();
            PgValues.require(closed.path("pending").isBoolean() && !closed.path("pending").asBoolean()
                    && effectId.equals(closed.path("effectId").textValue())
                    && request.decisionId().equals(closed.path("decisionId").textValue()), "对账未解除对应围栏");
            var detail = JsonNodeFactory.instance.objectNode().put("decisionId", request.decisionId())
                    .put("sessionKey", request.sessionKey()).put("effectId", effectId).put("revision", decision.revision())
                    .put("outcome", DecisionSnapshot.ReconciliationOutcome.fromStatus(decision.status()).name());
            mapper.audit(new ApprovalMapper.AuditChange(decision.answer().answeredByRlzyId(), ACTION, TARGET_TYPE,
                    request.decisionId(), detail));
            return;
        }
        throw new AstraException(ErrorCode.E_RELATION, "对账缺少对应的待处理围栏");
    }
}
