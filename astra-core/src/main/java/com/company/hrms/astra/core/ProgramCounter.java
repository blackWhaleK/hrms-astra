package com.company.hrms.astra.core;

import com.company.hrms.astra.ledger.DecisionSnapshot;
import com.company.hrms.astra.ledger.LedgerSnapshot;
import com.company.hrms.astra.ledger.LedgerState;
import com.company.hrms.astra.protocol.OpState;

import java.util.ArrayList;
import java.util.Objects;
import java.util.Optional;

import static com.company.hrms.astra.protocol.EventTypes.OP_MARK;

final class ProgramCounter {
    private static final SessionJournal.Register CELL = new SessionJournal.Register(OpState.REGISTER, OpState.REGISTER_KEY);

    private ProgramCounter() {
    }

    static Optional<OpState> read(LedgerSnapshot snapshot) {
        var cell = snapshot.state().registers().get(new com.company.hrms.astra.ledger.RegisterCell.Key(CELL.name(), CELL.key()));
        return cell == null ? Optional.empty() : Optional.of(CoreJson.read(cell.value(), OpState.class));
    }

    static void mark(SessionJournal.Batch batch, OpState.PhaseKind phase) {
        var status = read(batch.prior()).map(op -> op.control().status()).orElse(OpState.ControlStatus.RUNNING);
        mark(batch, phase, status);
    }

    static void mark(SessionJournal.Batch batch, OpState.PhaseKind phase, OpState.ControlStatus status) {
        var state = batch.state();
        var turn = Objects.requireNonNull(state.openTurn());
        var tools = phase == OpState.PhaseKind.TOOLS ? tools(state) : null;
        var op = new OpState(turn.number(), turn.lastStep(), turn.agentRevision(), new OpState.Control(status),
                state.taint(), new OpState.Phase(phase, tools), turn.modelPin());
        batch.register(OP_MARK, CELL, CoreJson.JSON.valueToTree(op));
    }

    private static OpState.ToolBatch tools(LedgerState state) {
        var calls = new ArrayList<OpState.ToolCall>();
        var turn = state.openTurn();
        turn.openStep().calls().forEach((id, call) -> {
            var decision = ApprovalDecisions.find(state, turn.number(), id);
            var status = OpState.ToolStatus.PENDING;
            if (call.completed()) {
                status = OpState.ToolStatus.COMPLETED;
            } else if (decision != null && decision.status() == DecisionSnapshot.Status.PENDING) {
                status = OpState.ToolStatus.AWAITING_APPROVAL;
            }
            calls.add(new OpState.ToolCall(id, call.name(), status, decision == null ? null : decision.request().decisionId()));
        });
        return new OpState.ToolBatch(calls);
    }
}
