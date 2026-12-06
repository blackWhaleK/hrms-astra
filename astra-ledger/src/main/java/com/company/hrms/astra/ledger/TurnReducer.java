package com.company.hrms.astra.ledger;

import com.company.hrms.astra.ledger.LedgerState.Step;
import com.company.hrms.astra.ledger.LedgerState.Turn;
import com.company.hrms.astra.protocol.OpState;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.Map;
import java.util.Set;

import static com.company.hrms.astra.ledger.LedgerFields.*;

final class TurnReducer {

    static final RegisterCell.Key OP_CELL = new RegisterCell.Key(OpState.REGISTER, OpState.REGISTER_KEY);
    private static final String TRIGGER = "trigger";
    private static final String APPROVAL_RESUME = "approval-resume";
    private static final String TO_REVISION = "toRevision";

    private TurnReducer() {
    }

    static LedgerState start(LedgerState state, JsonNode data) {
        require(state.openTurn() == null, "上个回合尚未闭合");
        int number = positiveInt(data, TURN);
        int revision = positiveInt(data, AGENT_REVISION);
        Turn parked = state.parkedTurn();
        if (APPROVAL_RESUME.equals(optionalText(data, TRIGGER))) {
            // 恢复沿用旧回合编号和版本，即使当前发布版本已变化。
            require(parked != null && parked.number() == number && parked.agentRevision() == revision,
                    "审批恢复必须使用挂起回合及锁定版本");
            require(parked.suspendedStep().calls().entrySet().stream()
                    .anyMatch(entry -> !entry.getValue().completed() && answeredApproval(state, parked, entry.getKey())),
                    "挂起回合尚无可处理的审批答复");
            return state.turn(state.lastTurn(), parked.forResume(), null);
        }
        require(parked == null && (long) number == (long) state.lastTurn() + 1, "新回合编号无效或仍有挂起回合");
        return state.turn(number, new Turn(number, revision, 0, null, null, Set.of(), false), null);
    }

    static LedgerState end(LedgerState state, JsonNode data) {
        Turn turn = current(state);
        require(positiveInt(data, TURN) == turn.number(), "结束事件与打开的回合不匹配");
        require(turn.openStep() == null && !turn.resuming(), "回合结束前必须先闭合步骤");
        require(state.effects().values().stream().allMatch(LedgerState.Effect::settled), "回合仍有未结算副作用");
        boolean parked = PARKED.equals(optionalText(data, REASON));
        require(parked == (turn.suspendedStep() != null), "挂起步骤必须随回合一起挂起");
        // 正常结束和审批挂起都清空程序计数器，恢复从账本冻结快照重建。
        return state.turn(state.lastTurn(), null, parked ? turn : null).register(OP_CELL, null);
    }

    static LedgerState startStep(LedgerState state, JsonNode data) {
        Turn turn = current(state);
        require(turn.openStep() == null, "上个步骤尚未闭合");
        int number = positiveInt(data, STEP);
        Step suspended = turn.suspendedStep();
        if (suspended != null) {
            require(turn.resuming() && suspended.number() == number, "必须重开回合后才能继续挂起的步骤");
            return changeStep(state, suspended, null);
        }
        require((long) number == (long) turn.lastStep() + 1, "步骤编号不连续");
        return changeStep(state, new Step(number, Map.of()), null);
    }

    static LedgerState endStep(LedgerState state, JsonNode data) {
        Step step = step(state);
        require(positiveInt(data, STEP) == step.number(), "结束事件与打开的步骤不匹配");
        boolean parked = PARKED.equals(optionalText(data, REASON));
        require(parked == step.hasPendingCalls(), "普通步骤结束前须完成工具批次，挂起步骤须保留未完成调用");
        if (parked) {
            require(step.calls().entrySet().stream().anyMatch(entry -> !entry.getValue().completed()
                    && pendingApproval(state, current(state), entry.getKey())), "挂起步骤缺少待审批调用");
        }
        require(state.effects().values().stream().allMatch(LedgerState.Effect::settled), "步骤仍有未结算副作用");
        return changeStep(state, null, parked ? step : null);
    }

    private static boolean pendingApproval(LedgerState state, Turn turn, String id) {
        DecisionSnapshot approval = state.approvalFor(turn.number(), id);
        return approval != null && approval.status() == DecisionSnapshot.Status.PENDING;
    }

    private static boolean answeredApproval(LedgerState state, Turn turn, String id) {
        DecisionSnapshot approval = state.approvalFor(turn.number(), id);
        return approval != null && switch (approval.status()) {
            case APPROVED, REJECTED, EXPIRED -> true;
            case PENDING, CONSUMED -> false;
        };
    }

    static LedgerState validatePin(LedgerState state, JsonNode data) {
        Turn turn = current(state);
        String field = data.has(TO_REVISION) ? TO_REVISION : AGENT_REVISION;
        require(positiveInt(data, field) == turn.agentRevision(), "回合锁定版本不可修改");
        return state;
    }

    static Turn current(LedgerState state) {
        Turn turn = state.openTurn();
        require(turn != null, "事件需要已打开的回合");
        return turn;
    }

    static Step step(LedgerState state) {
        Step step = current(state).openStep();
        require(step != null, "事件需要已打开的步骤");
        return step;
    }

    static LedgerState changeStep(LedgerState state, Step open, Step suspended) {
        return state.turn(state.lastTurn(), current(state).withStep(open, suspended), null);
    }
}
