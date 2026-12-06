package com.company.hrms.astra.core;

import com.company.hrms.astra.ledger.DecisionSnapshot;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.protocol.JcsCanonicalizer;
import com.company.hrms.astra.protocol.Sha256;
import com.company.hrms.astra.spi.loop.StepOutcome;
import com.company.hrms.astra.spi.model.ModelToolCall;
import com.company.hrms.astra.spi.scope.DataScope;

import static com.company.hrms.astra.protocol.EventTypes.REQUEST_HEADER;

final class ToolBatchRunner {
    private final SessionJournal journal;
    private final Ports ports;
    private final ToolGate gate = new ToolGate();

    ToolBatchRunner(SessionJournal journal, Ports ports) {
        this.journal = journal;
        this.ports = ports;
    }

    StepOutcome advance(boolean cancelled) {
        var next = journal.update(batch -> prepare(batch, cancelled));
        if (next.execution() == null) {
            return next.outcome();
        }
        var invocation = next.execution();
        EffectRuntime.Execution execution;
        try {
            execution = ports.effects().execute(invocation);
        } catch (AstraException rejected) {
            return journal.update(batch -> {
                ToolResults.reject(batch, callOf(invocation), rejected.code(), rejected.getMessage());
                return StepOutcome.RUNNING;
            });
        }
        return journal.update(batch -> {
            ports.effects().settle(batch, invocation, execution);
            ports.results().complete(batch, invocation, execution);
            return StepOutcome.RUNNING;
        });
    }

    private Preparation prepare(SessionJournal.Batch batch, boolean cancelled) {
        var turn = batch.state().openTurn();
        var pending = turn.openStep().calls().entrySet().stream().filter(entry -> !entry.getValue().completed())
                .findFirst().orElse(null);
        if (pending == null) {
            return Preparation.done(cancelled ? TurnLifecycle.end(batch, "cancelled") : TurnLifecycle.nextStep(batch));
        }
        var call = ModelHistory.pendingCall(batch.prior(), pending.getKey());
        var identity = journal.identity();
        var revision = ports.revisions().resolve(identity.agentId(), batch.prior());
        if (batch.state().effects().values().stream().anyMatch(effect ->
                Long.valueOf(pending.getValue().callSeq()).equals(effect.toolCallSeq()))) {
            return Preparation.execute(ToolGate.restore(identity.actor(), revision, call));
        }
        if (cancelled) {
            ToolResults.reject(batch, call, ErrorCode.E_FORBIDDEN, "回合已取消，工具未执行。");
            return Preparation.done(StepOutcome.RUNNING);
        }
        try {
            requireDisclosed(batch, call.name());
            if (Disclosure.builtIn(call.name())) {
                var plan = ports.prompts().compose(revision, identity.actor(), batch.prior(), ModelHistory.read(batch.prior()));
                ToolResults.disclose(batch, call, Disclosure.execute(call, plan));
                return Preparation.done(StepOutcome.RUNNING);
            }
            var invocation = gate.check(batch, new ToolGate.Input(identity.actor(), ports.scope(), revision, call));
            return approve(batch, invocation);
        } catch (AstraException rejected) {
            ToolResults.reject(batch, call, rejected.code(), rejected.getMessage());
            return Preparation.done(StepOutcome.RUNNING);
        }
    }

    private Preparation approve(SessionJournal.Batch batch, ToolExecution invocation) {
        if (!invocation.tool().definition().meta().outward()) {
            return Preparation.execute(invocation);
        }
        var turn = batch.state().openTurn();
        var existing = ApprovalDecisions.find(batch.state(), turn.number(), invocation.toolUseId());
        if (existing == null) {
            var route = ports.decisions().route(DecisionSnapshot.Kind.TOOL_APPROVAL, invocation.name());
            String id = Sha256.hex(JcsCanonicalizer.canonicalize(CoreJson.JSON.createArrayNode()
                    .add(batch.state().sessionKey()).add(turn.number()).add(invocation.toolUseId())));
            ports.decisions().create(batch, invocation, new DecisionService.Ticket(id, DecisionSnapshot.Kind.TOOL_APPROVAL, route));
            return Preparation.done(TurnLifecycle.end(batch, "parked"));
        }
        return switch (existing.status()) {
            case APPROVED, CONSUMED -> Preparation.execute(invocation);
            case PENDING -> Preparation.done(TurnLifecycle.end(batch, "parked"));
            case REJECTED, EXPIRED -> {
                ToolResults.reject(batch, callOf(invocation), ErrorCode.E_FORBIDDEN, "申请被拒绝或已过期。");
                yield Preparation.done(StepOutcome.RUNNING);
            }
        };
    }

    private static void requireDisclosed(SessionJournal.Batch batch, String toolName) {
        var events = batch.prior().events();
        for (int index = events.size() - 1; index >= 0; index--) {
            var event = events.get(index).event();
            if (REQUEST_HEADER.equals(event.type())) {
                for (var name : event.data().path("disclosedTools")) {
                    if (toolName.equals(name.asText())) {
                        return;
                    }
                }
                break;
            }
        }
        throw new AstraException(ErrorCode.E_FORBIDDEN, "本步尚未披露该工具");
    }

    private static ModelToolCall callOf(ToolExecution invocation) {
        return new ModelToolCall(invocation.toolUseId(), invocation.name(), "");
    }

    record Ports(RevisionPinResolver revisions, DataScope scope, PromptComposer prompts, DecisionService decisions,
                 EffectRuntime effects, ToolResults results) {
    }

    private record Preparation(StepOutcome outcome, ToolExecution execution) {
        static Preparation done(StepOutcome outcome) {
            return new Preparation(outcome, null);
        }

        static Preparation execute(ToolExecution invocation) {
            return new Preparation(null, invocation);
        }
    }
}
