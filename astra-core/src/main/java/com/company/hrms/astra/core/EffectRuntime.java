package com.company.hrms.astra.core;

import com.company.hrms.astra.ledger.DecisionSnapshot;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.protocol.JcsCanonicalizer;
import com.company.hrms.astra.protocol.OpState;
import com.company.hrms.astra.protocol.Sha256;
import com.company.hrms.astra.protocol.Trust;
import com.company.hrms.astra.spi.hrms.HrmsGateway;
import com.company.hrms.astra.spi.tool.ToolInvocation;
import com.company.hrms.astra.spi.tool.ToolResult;

import java.time.Duration;
import java.util.HashSet;
import java.util.Optional;

import static com.company.hrms.astra.protocol.EventTypes.EFFECT_INTENT;
import static com.company.hrms.astra.protocol.EventTypes.EFFECT_SETTLED;

final class EffectRuntime {
    private final SessionJournal journal;
    private final HrmsGateway gateway;
    private final DecisionService decisions;

    EffectRuntime(SessionJournal journal, HrmsGateway gateway, DecisionService decisions) {
        this.journal = journal;
        this.gateway = gateway;
        this.decisions = decisions;
    }

    Execution execute(ToolExecution invocation) {
        if (invocation.tool().definition().meta().readOnly()) {
            try {
                return new Execution(Outcome.OK, invoke(invocation, null), null, null);
            } catch (RuntimeException failure) {
                return failed(failure, null);
            }
        }
        var intent = journal.update(batch -> prepare(batch, invocation));
        if (!invocation.local() && !intent.fresh()) {
            return recover(invocation, intent);
        }
        try {
            return new Execution(Outcome.OK, invoke(invocation, intent.effectId()), intent, null);
        } catch (RuntimeException failure) {
            // 本地写由回执保障重入，不存在 HR 单据，不能转入外部查单或对账。
            if (invocation.local()) {
                return failed(failure, intent);
            }
            // 意图已提交。只有已确认未执行的标准写请求可以直接失败结算，其他异常保留原键查单。
            if (invocation.tool().operation() != null && failure instanceof AstraException rejected
                    && HrmsGateway.isRejectedWrite(rejected)) {
                return new Execution(Outcome.FAILED, new ToolResult("HRMS 已拒绝申请，未创建业务单据。",
                        Trust.TRUSTED, null), intent, rejected.code());
            }
            return recover(invocation, intent);
        }
    }

    private static Execution failed(RuntimeException failure, Intent intent) {
        var code = failure instanceof AstraException known ? known.code() : ErrorCode.E_SEAM_MISSING;
        String message = code == ErrorCode.E_QUOTA ? "超出文件大小或工作区配额，请减少输出。" : "工具调用失败。";
        return new Execution(Outcome.FAILED, new ToolResult(message, Trust.TRUSTED, null), intent, code);
    }

    private Intent prepare(SessionJournal.Batch batch, ToolExecution invocation) {
        var turn = batch.state().openTurn();
        long callSeq = turn.openStep().calls().get(invocation.toolUseId()).callSeq();
        var existing = batch.state().effects().values().stream()
                .filter(effect -> Long.valueOf(callSeq).equals(effect.toolCallSeq())).findFirst();
        if (existing.isPresent()) {
            // 冷恢复只认已落账的键，即使将来新意图的生成规则发生变化。
            var data = batch.prior().events().get(Math.toIntExact(existing.get().intentSeq() - 1)).event().data();
            if (invocation.local()) {
                if (!"LOCAL".equals(data.path("effectKind").asText())) {
                    throw new AstraException(ErrorCode.E_LEDGER_INTEGRITY, "本地副作用与原意图不匹配");
                }
                return new Intent(data.path("effectId").textValue(), null, false);
            }
            var members = new HashSet<String>();
            data.path("eligible_rlzy_ids").forEach(node -> members.add(node.asText()));
            var route = new ApprovalRouter.Route(data.path("groupId").asText(), members,
                    Duration.parse(data.path("expiry").asText()), data.path("forbidSelfApproval").asBoolean());
            return new Intent(data.path("effectId").textValue(), route, false);
        }
        if (ProgramCounter.read(batch.prior()).orElseThrow().control().status() == OpState.ControlStatus.CANCEL_REQUESTED) {
            throw new com.company.hrms.astra.protocol.AstraException(com.company.hrms.astra.protocol.ErrorCode.E_FORBIDDEN,
                    "回合已请求取消");
        }
        String effectId = Sha256.hex(JcsCanonicalizer.canonicalize(CoreJson.JSON.createArrayNode()
                .add(journal.identity().sessionKey()).add(callSeq)));
        if (invocation.local()) {
            batch.add(EFFECT_INTENT, CoreJson.object().put("effectId", effectId)
                    .put("toolUseId", invocation.toolUseId()).put("effectKind", "LOCAL"));
            ProgramCounter.mark(batch, OpState.PhaseKind.TOOLS);
            return new Intent(effectId, null, true);
        }
        var route = decisions.route(DecisionSnapshot.Kind.UNKNOWN_OUTCOME, invocation.name());
        var data = CoreJson.object().put("effectId", effectId).put("toolUseId", invocation.toolUseId())
                .put("groupId", route.groupId()).put("expiry", route.expiry().toString())
                .put("forbidSelfApproval", route.forbidSelfApproval());
        var members = data.putArray("eligible_rlzy_ids");
        route.memberRlzyIds().forEach(members::add);
        var approval = ApprovalDecisions.find(batch.state(), turn.number(), invocation.toolUseId());
        if (approval != null && approval.status() == DecisionSnapshot.Status.APPROVED) {
            DecisionService.consume(batch, approval);
        }
        batch.add(EFFECT_INTENT, data);
        ProgramCounter.mark(batch, OpState.PhaseKind.TOOLS);
        return new Intent(effectId, route, true);
    }

    private ToolResult invoke(ToolExecution invocation, String effectId) {
        var identity = journal.identity();
        var request = new ToolInvocation(identity.sessionKey(), identity.actor(), invocation.toolUseId(),
                invocation.arguments(), effectId);
        return java.util.Objects.requireNonNull(invocation.tool().definition().handler().execute(request));
    }

    private Execution recover(ToolExecution invocation, Intent intent) {
        var receipt = receipt(invocation, intent);
        if (receipt.isEmpty()) {
            return new Execution(Outcome.UNKNOWN, new ToolResult("上一笔申请结果尚未确认，须核验或对账。",
                    Trust.TRUSTED, null), intent, ErrorCode.E_VERIFICATION_REQUIRED);
        }
        var verified = receipt.get();
        // 查单与正常写回执采用同一摘要形态，下游值继续按不可信工具输出处理。
        var summary = CoreJson.object().put("receipt_id", verified.receiptId()).put("status", verified.status());
        return new Execution(Outcome.OK, new ToolResult(summary.toString(), Trust.UNTRUSTED, null), intent, null);
    }

    private Optional<HrmsGateway.WriteReceipt> receipt(ToolExecution invocation, Intent intent) {
        var operation = invocation.tool().operation();
        if (operation == null) {
            // 没有已知查单端口时保留 UNKNOWN 与围栏，禁止猜测业务域或重新发写请求。
            return Optional.empty();
        }
        var lookup = new HrmsGateway.ReceiptLookup(journal.identity().actor().rlzyId(), operation, intent.effectId());
        try {
            return gateway.findReceiptByIdempotencyKey(lookup);
        } catch (RuntimeException failure) {
            return Optional.empty();
        }
    }

    void settle(SessionJournal.Batch batch, ToolExecution invocation, Execution execution) {
        var intent = execution.intent();
        if (intent != null) {
            var settled = CoreJson.object().put("effectId", intent.effectId())
                    .put("toolUseId", invocation.toolUseId()).put("outcome", execution.outcome().eventValue);
            if (invocation.local()) {
                settled.put("effectKind", "LOCAL");
                if (execution.errorCode() != null) {
                    settled.put("errorCode", execution.errorCode().name());
                }
            }
            batch.add(EFFECT_SETTLED, settled);
            if (execution.outcome() == Outcome.UNKNOWN) {
                var ticket = new DecisionService.Ticket("reconcile-" + intent.effectId().substring(0, 48),
                        DecisionSnapshot.Kind.UNKNOWN_OUTCOME, intent.route());
                UncertainEffectFence.lock(batch, invocation, intent.effectId(), ticket.id());
                decisions.create(batch, invocation, ticket);
            }
        } else if (execution.outcome() == Outcome.OK) {
            UncertainEffectFence.verify(batch, invocation);
        }
    }

    enum Outcome {
        OK("ok"),
        FAILED("failed"),
        UNKNOWN("unknown");

        private final String eventValue;

        Outcome(String eventValue) {
            this.eventValue = eventValue;
        }
    }

    record Execution(Outcome outcome, ToolResult result, Intent intent, ErrorCode errorCode) {
    }

    record Intent(String effectId, ApprovalRouter.Route route, boolean fresh) {
    }
}
