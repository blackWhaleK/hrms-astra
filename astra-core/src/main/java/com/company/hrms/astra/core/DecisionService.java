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
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;

import static com.company.hrms.astra.protocol.EventTypes.DECISION_STATE;

final class DecisionService {
    static final int MAX_ANSWER_REASON = 512;
    private static final Duration QUESTION_TTL = Duration.ofDays(90);
    private static final String ADMIN_ROLE = "ADMIN";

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

    void ask(SessionJournal.Batch batch, ToolExecution invocation, String id) {
        QuestionValidation.checkQuestions(invocation.arguments().path("questions"));
        String owner = journal.identity().actor().rlzyId();
        var route = new ApprovalRouter.Route(DecisionSnapshot.OWNER_GROUP, Set.of(owner), QUESTION_TTL, false);
        create(batch, invocation, new Ticket(id, DecisionSnapshot.Kind.USER_QUESTION, route));
    }

    DecisionSnapshot answerQuestion(String id, Actor actor, int expectedRevision, JsonNode response) {
        return journal.update(batch -> {
            var previous = batch.state().decisions().get(id);
            if (actor == null || !journal.identity().actor().rlzyId().equals(actor.rlzyId())
                    || previous == null || previous.request().kind() != DecisionSnapshot.Kind.USER_QUESTION
                    || !previous.request().requesterRlzyId().equals(actor.rlzyId())) {
                throw forbidden();
            }
            requireExpectedRevision(previous, expectedRevision);
            var data = data(batch, id);
            if (response != null) {
                QuestionValidation.checkAnswer(previous.request().argsPreview().path("questions"), response);
                // 完整答复只写账本，不能借用有长度限制的审批意见列。
                data.set("response", response.deepCopy());
            }
            recordAnswer(batch, previous, data, new Reply(actor, response != null, null, expectedRevision), clock.instant());
            return batch.state().decisions().get(id);
        });
    }

    void create(SessionJournal.Batch batch, ToolExecution invocation, Ticket ticket) {
        var identity = journal.identity();
        var turn = batch.state().openTurn();
        var now = clock.instant();
        var presentation = ticket.kind() == DecisionSnapshot.Kind.USER_QUESTION
                ? new ApprovalPresentation("等待本人确认", invocation.arguments()) : ApprovalPresentation.from(invocation);
        var data = CoreJson.object().put("decisionId", ticket.id()).put("kind", ticket.kind().name())
                .put("groupId", ticket.route().groupId()).put("turn", turn.number())
                .put("pinnedAgentRevision", turn.agentRevision()).put("agentId", identity.agentId())
                .put("toolName", invocation.name()).put("toolUseId", invocation.toolUseId())
                .put("requester_rlzy_id", identity.actor().rlzyId()).put("requesterName", identity.actor().name())
                .put("summary", presentation.summary()).put("revision", 1)
                .put("status", "PENDING").put("forbidSelfApproval", ticket.route().forbidSelfApproval())
                .put("createdAt", now.toString()).put("expiresAt", now.plus(ticket.route().expiry()).toString());
        data.set("argsPreview", presentation.preview());
        if (identity.actor().deptName() != null) {
            data.put("requesterDeptName", identity.actor().deptName());
        }
        var members = data.putArray("eligible_rlzy_ids");
        ticket.route().memberRlzyIds().forEach(members::add);
        write(batch, ticket.id(), data, null);
    }

    DecisionSnapshot answer(String id, Reply reply) {
        String reason = reply.reason();
        SpiChecks.require(reason == null || !reason.isBlank() && reason.codePointCount(0, reason.length()) <= MAX_ANSWER_REASON,
                "answerReason");
        return journal.update(batch -> {
            var previous = batch.state().decisions().get(id);
            SpiChecks.require(previous != null, "decisionId");
            if (previous.request().kind() != DecisionSnapshot.Kind.TOOL_APPROVAL) {
                throw forbidden();
            }
            var data = data(batch, id);
            requireEligible(previous, data, reply.actor());
            requireExpectedRevision(previous, reply.expectedRevision());
            Instant now = clock.instant();
            if (now.isBefore(previous.request().expiresAt())) {
                recordAnswer(batch, previous, data, reply, now);
            } else {
                expire(batch, previous);
            }
            markActive(batch);
            return batch.state().decisions().get(id);
        });
    }

    DecisionSnapshot reconcile(SessionRuntime.Reconciliation command) {
        return reconcile(journal, clock, command);
    }

    static DecisionSnapshot reconcile(SessionJournal journal, Clock clock, SessionRuntime.Reconciliation command) {
        return journal.update(batch -> {
            var id = command.decisionId();
            var previous = batch.state().decisions().get(id);
            if (!command.actor().roles().contains(ADMIN_ROLE)
                    || previous == null || previous.request().kind() != DecisionSnapshot.Kind.UNKNOWN_OUTCOME) {
                throw forbidden();
            }
            var request = previous.request();
            if (request.forbidSelfApproval() && request.requesterRlzyId().equals(command.actor().rlzyId())) {
                throw forbidden();
            }
            // 旧版曾使对账单过期，现仅允许尚有对应围栏的历史单完成一次对账。
            boolean open = previous.status() == DecisionSnapshot.Status.PENDING
                    || previous.status() == DecisionSnapshot.Status.EXPIRED;
            if (!open || previous.revision() != command.expectedRevision()) {
                throw changed(previous);
            }
            var reply = new Reply(command.actor(), command.outcome() == DecisionSnapshot.ReconciliationOutcome.CONFIRMED_CREATED,
                    command.reason(), command.expectedRevision());
            recordAnswer(batch, previous, data(batch, id), reply, clock.instant());
            UncertainEffectFence.reconcile(batch, id);
            markActive(batch);
            return batch.state().decisions().get(id);
        });
    }

    private void requireEligible(DecisionSnapshot decision, ObjectNode data, Actor approver) {
        var request = decision.request();
        if (request.forbidSelfApproval() && request.requesterRlzyId().equals(approver.rlzyId())) {
            throw forbidden();
        }
        for (var eligible : data.path("eligible_rlzy_ids")) {
            if (approver.rlzyId().equals(eligible.textValue())
                    && router.isCurrentMember(request.groupId(), approver.rlzyId())) {
                return;
            }
        }
        throw forbidden();
    }

    private static AstraException forbidden() {
        return new AstraException(ErrorCode.E_FORBIDDEN, "当前身份无权作答");
    }

    private static void requireExpectedRevision(DecisionSnapshot decision, Integer expectedRevision) {
        if (decision.status() != DecisionSnapshot.Status.PENDING
                || expectedRevision != null && expectedRevision != decision.revision()) {
            throw changed(decision);
        }
    }

    private static AstraException changed(DecisionSnapshot decision) {
        return new AstraException(ErrorCode.E_VERIFICATION_REQUIRED, "决策状态已变化",
                Map.of("revision", decision.revision(), "status", decision.status().name()));
    }

    private static void recordAnswer(SessionJournal.Batch batch, DecisionSnapshot previous, ObjectNode data,
                                     Reply reply, Instant now) {
        var approver = reply.actor();
        String id = previous.request().decisionId();
        data.put("status", reply.approve() ? "APPROVED" : "REJECTED").put("revision", previous.revision() + 1)
                .put("answered_by_rlzy_id", approver.rlzyId()).put("answeredByName", approver.name())
                .put("answeredAt", now.toString());
        if (reply.reason() != null) {
            data.put("answerReason", reply.reason());
        }
        write(batch, id, data, approver);
    }

    void expireDue(SessionJournal.Batch batch) {
        for (var decision : batch.state().decisions().values()) {
            if (decision.request().kind() == DecisionSnapshot.Kind.TOOL_APPROVAL
                    && decision.status() == DecisionSnapshot.Status.PENDING
                    && !clock.instant().isBefore(decision.request().expiresAt())) {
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

    record Reply(Actor actor, boolean approve, String reason, Integer expectedRevision) {
    }

    record Ticket(String id, DecisionSnapshot.Kind kind, ApprovalRouter.Route route) {
    }
}
