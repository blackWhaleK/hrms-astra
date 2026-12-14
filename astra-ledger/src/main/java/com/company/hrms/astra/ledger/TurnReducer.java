package com.company.hrms.astra.ledger;

import com.company.hrms.astra.ledger.LedgerState.Step;
import com.company.hrms.astra.ledger.LedgerState.Turn;
import com.company.hrms.astra.protocol.ModelPin;
import com.company.hrms.astra.protocol.OpState;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.Map;
import java.util.Objects;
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
        if (data.has("requestedModelProvider") || data.has("modelFallback")) {
            // 只有新输入能触发回退，恢复事件不得伪造第二次选档。
            require("user-prompt".equals(optionalText(data, TRIGGER)) && data.path("modelFallback").booleanValue()
                    && !text(data, "requestedModelProvider").equals(text(data, "modelProvider")), "回合模型回退记录无效");
        }
        if (APPROVAL_RESUME.equals(optionalText(data, TRIGGER))) {
            // 恢复沿用旧回合编号和版本，即使当前发布版本已变化。
            require(parked != null && parked.number() == number && parked.agentRevision() == revision,
                    "审批恢复必须使用挂起回合及锁定版本");
            require(Objects.equals(parked.modelPin(), modelPin(data)), "审批恢复必须使用挂起回合的模型");
            require(parked.suspendedStep().calls().entrySet().stream()
                    .anyMatch(entry -> !entry.getValue().completed() && answeredApproval(state, parked, entry.getKey())),
                    "挂起回合尚无可处理的审批答复");
            return state.turn(state.lastTurn(), parked.forResume(), null);
        }
        require(parked == null && (long) number == (long) state.lastTurn() + 1, "新回合编号无效或仍有挂起回合");
        return state.turn(number, new Turn(number, revision, 0, null, null, Set.of(), false, modelPin(data)), null);
    }

    private static ModelPin modelPin(JsonNode data) {
        // 兼容升级前没有档位字段的回合。新快照必须完整，禁止缺失流式开关被静默解释为 false。
        if (!data.has("model") && !data.has("modelProvider") && !data.has("streamingEnabled")) {
            return null;
        }
        require(data.path("streamingEnabled").isBoolean(), "回合缺少流式开关");
        return new ModelPin(optionalText(data, "modelProvider"), text(data, "model"),
                data.path("streamingEnabled").booleanValue());
    }

    static void verifyModel(Turn turn, JsonNode data) {
        if (turn != null && turn.modelPin() != null) {
            require(turn.modelPin().equals(modelPin(data)), "推理或用量与回合锁定模型不一致");
        }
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
