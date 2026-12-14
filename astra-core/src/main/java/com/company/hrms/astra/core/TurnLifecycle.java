package com.company.hrms.astra.core;

import com.company.hrms.astra.ledger.DecisionSnapshot;
import com.company.hrms.astra.ledger.LedgerState;
import com.company.hrms.astra.protocol.OpState;
import com.company.hrms.astra.spi.loop.LoopContext.ParkedResume;
import com.company.hrms.astra.spi.loop.StepOutcome;

import static com.company.hrms.astra.protocol.EventTypes.*;

final class TurnLifecycle {
    private TurnLifecycle() {
    }

    static void openStep(SessionJournal.Batch batch, OpState.PhaseKind phase) {
        int step = batch.state().openTurn().lastStep() + 1;
        batch.add(STEP_START, CoreJson.object().put("step", step));
        ProgramCounter.mark(batch, phase);
    }

    static StepOutcome nextStep(SessionJournal.Batch batch) {
        closeStep(batch, "completed");
        ProgramCounter.mark(batch, OpState.PhaseKind.CHECKPOINT);
        return StepOutcome.RUNNING;
    }

    static StepOutcome end(SessionJournal.Batch batch, String reason) {
        var turn = batch.state().openTurn();
        if (turn.openStep() != null) {
            closeStep(batch, reason);
        }
        batch.add(TURN_END, CoreJson.object().put("turn", turn.number()).put("reason", reason));
        return "parked".equals(reason) ? StepOutcome.PARKED : StepOutcome.TURN_ENDED;
    }

    static ParkedResume resume(SessionJournal.Batch batch, DecisionService decisions) {
        var parked = batch.state().parkedTurn();
        if (parked == null) {
            return ParkedResume.NONE;
        }
        decisions.expireDue(batch);
        boolean answered = parked.suspendedStep().calls().entrySet().stream().anyMatch(entry ->
                !entry.getValue().completed() && answered(batch.state(), parked.number(), entry.getKey()));
        if (!answered) {
            return ParkedResume.WAITING;
        }
        // 从已验证的账本恢复，挂起期间的 FOLLOW_UP 和当前目录都不能重选本回合模型。
        var start = parked.modelPin() == null ? CoreJson.object() : parked.modelPin().fields();
        batch.add(TURN_START, start.put("turn", parked.number()).put("trigger", "approval-resume")
                .put("agentRevision", parked.agentRevision()));
        batch.add(STEP_START, CoreJson.object().put("step", parked.lastStep()));
        ProgramCounter.mark(batch, OpState.PhaseKind.TOOLS);
        return ParkedResume.OPENED;
    }

    private static boolean answered(LedgerState state, int turn, String id) {
        var decision = ApprovalDecisions.find(state, turn, id);
        return decision != null && switch (decision.status()) {
            case APPROVED, REJECTED, EXPIRED -> true;
            case PENDING, CONSUMED -> false;
        };
    }

    private static void closeStep(SessionJournal.Batch batch, String reason) {
        batch.add(STEP_END, CoreJson.object().put("step", batch.state().openTurn().openStep().number())
                .put("reason", reason));
    }
}
