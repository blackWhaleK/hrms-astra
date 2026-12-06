package com.company.hrms.astra.core;

import com.company.hrms.astra.ledger.DecisionSnapshot;
import com.company.hrms.astra.ledger.RegisterCell;
import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.protocol.OpState;
import com.company.hrms.astra.protocol.Origin;
import com.company.hrms.astra.protocol.Trust;
import com.company.hrms.astra.spi.SpiChecks;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Clock;

import static com.company.hrms.astra.protocol.EventTypes.DECISION_STATE;

final class DecisionService {
    private final SessionJournal journal;
    private final ApprovalRouter router;
    private final Clock clock;

    DecisionService(SessionJournal journal, ApprovalRouter router, Clock clock) {
        this.journal = journal;
        this.router = router;
        this.clock = clock;
    }

    ApprovalRouter.Route route(DecisionSnapshot.Kind kind, String toolName) {
        var identity = journal.identity();
        return router.route(new ApprovalRouter.Request(kind, identity.actor(), identity.agentId(), toolName))
                .orElseThrow(() -> new AstraException(ErrorCode.E_FORBIDDEN, "工具缺少可用的审批或对账路由"));
    }

    void create(SessionJournal.Batch batch, ToolExecution invocation, Ticket ticket) {
        var identity = journal.identity();
        var turn = batch.state().openTurn();
        var now = clock.instant();
        var data = CoreJson.object().put("decisionId", ticket.id()).put("kind", ticket.kind().name())
                .put("groupId", ticket.route().groupId()).put("turn", turn.number())
                .put("pinnedAgentRevision", turn.agentRevision()).put("agentId", identity.agentId())
                .put("toolName", invocation.name()).put("toolUseId", invocation.toolUseId())
                .put("requester_rlzy_id", identity.actor().rlzyId()).put("requesterName", identity.actor().name())
                .put("summary", invocation.tool().definition().schema().description()).put("revision", 1)
                .put("status", "PENDING").put("forbidSelfApproval", ticket.route().forbidSelfApproval())
                .put("createdAt", now.toString()).put("expiresAt", now.plus(ticket.route().expiry()).toString());
        data.set("argsPreview", invocation.arguments());
        if (identity.actor().deptName() != null) {
            data.put("requesterDeptName", identity.actor().deptName());
        }
        var members = data.putArray("eligible_rlzy_ids");
        ticket.route().memberRlzyIds().forEach(members::add);
        write(batch, ticket.id(), data, null);
    }

    void answer(String id, Actor approver, boolean approve) {
        answer(id, approver, approve, null);
    }

    void answer(String id, Actor approver, boolean approve, String reason) {
        SpiChecks.require(reason == null || !reason.isBlank() && reason.codePointCount(0, reason.length()) <= 512,
                "answerReason");
        journal.update(batch -> {
            var previous = pending(batch, id);
            var data = data(batch, id);
            boolean member = false;
            for (var candidate : data.path("eligible_rlzy_ids")) {
                member |= approver.rlzyId().equals(candidate.textValue());
            }
            if (!member || (approve && previous.request().forbidSelfApproval()
                    && previous.request().requesterRlzyId().equals(approver.rlzyId()))) {
                throw new AstraException(ErrorCode.E_FORBIDDEN, "当前身份无权作答");
            }
            answer(batch, previous, data, new Reply(approver, approve, reason));
            markActive(batch);
            return null;
        });
    }

    private void answer(SessionJournal.Batch batch, DecisionSnapshot previous, ObjectNode data, Reply reply) {
        var approver = reply.actor();
        boolean approve = reply.approve();
        String id = previous.request().decisionId();
        if (!clock.instant().isBefore(previous.request().expiresAt())) {
            expire(batch, previous);
            return;
        }
        data.put("status", approve ? "APPROVED" : "REJECTED").put("revision", previous.revision() + 1)
                .put("answered_by_rlzy_id", approver.rlzyId()).put("answeredByName", approver.name())
                .put("answeredAt", clock.instant().toString());
        if (reply.reason() != null) {
            data.put("answerReason", reply.reason());
        }
        write(batch, id, data, approver);
        if (previous.request().kind() == DecisionSnapshot.Kind.UNKNOWN_OUTCOME) {
            UncertainEffectFence.reconcile(batch, id);
        }
    }

    void expireDue(SessionJournal.Batch batch) {
        for (var decision : batch.state().decisions().values()) {
            if (decision.status() == DecisionSnapshot.Status.PENDING && !clock.instant().isBefore(decision.request().expiresAt())) {
                expire(batch, decision);
            }
        }
    }

    private static void expire(SessionJournal.Batch batch, DecisionSnapshot decision) {
        String id = decision.request().decisionId();
        write(batch, id, data(batch, id).put("status", "EXPIRED").put("revision", decision.revision() + 1), null);
    }

    static void consume(SessionJournal.Batch batch, DecisionSnapshot decision) {
        String id = decision.request().decisionId();
        write(batch, id, data(batch, id).put("status", "CONSUMED").put("revision", decision.revision() + 1), null);
    }

    private static DecisionSnapshot pending(SessionJournal.Batch batch, String id) {
        var decision = batch.state().decisions().get(id);
        SpiChecks.require(decision != null && decision.status() == DecisionSnapshot.Status.PENDING, "decision.status");
        return decision;
    }

    private static ObjectNode data(SessionJournal.Batch batch, String id) {
        return (ObjectNode) batch.state().registers().get(new RegisterCell.Key(DECISION_STATE, id)).value();
    }

    private static void write(SessionJournal.Batch batch, String id, ObjectNode data, Actor actor) {
        batch.add(new SessionJournal.Body(DECISION_STATE, data, actor == null ? Origin.SYSTEM : Origin.PRINCIPAL,
                Trust.TRUSTED), new SessionJournal.Register(DECISION_STATE, id), actor, null);
    }

    private static void markActive(SessionJournal.Batch batch) {
        ProgramCounter.read(batch.prior()).filter(op -> op.phase().kind() == OpState.PhaseKind.TOOLS)
                .ifPresent(op -> ProgramCounter.mark(batch, OpState.PhaseKind.TOOLS));
    }

    private record Reply(Actor actor, boolean approve, String reason) {
    }

    record Ticket(String id, DecisionSnapshot.Kind kind, ApprovalRouter.Route route) {
    }
}
