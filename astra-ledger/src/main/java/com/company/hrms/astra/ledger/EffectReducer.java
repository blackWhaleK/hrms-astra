package com.company.hrms.astra.ledger;

import com.company.hrms.astra.ledger.LedgerState.Call;
import com.company.hrms.astra.ledger.LedgerState.Effect;
import com.company.hrms.astra.ledger.LedgerState.Step;
import com.company.hrms.astra.protocol.Event;
import com.fasterxml.jackson.databind.JsonNode;

import static com.company.hrms.astra.ledger.LedgerFields.*;

final class EffectReducer {

    private EffectReducer() {
    }

    static LedgerState call(LedgerState state, Event event, JsonNode data) {
        TurnReducer.step(state);
        var turn = TurnReducer.current(state);
        String id = text(data, TOOL_USE_ID);
        require(!turn.toolUseIds().contains(id), "同一回合内工具调用标识不可重复");
        Call call = new Call(text(data, TOOL_NAME), event.seq(), null);
        return state.turn(state.lastTurn(), turn.withCall(id, call), null);
    }

    static LedgerState result(LedgerState state, Event event, JsonNode data) {
        Step step = TurnReducer.step(state);
        String id = text(data, TOOL_USE_ID);
        Call call = pendingCall(step, id);
        String name = optionalText(data, TOOL_NAME);
        require(name == null || name.equals(call.name()), "工具结果与调用名称不一致");
        DecisionSnapshot approval = state.approvalFor(TurnReducer.current(state).number(), id);
        boolean skipped = event.origin() == com.company.hrms.astra.protocol.Origin.SYSTEM
                && data.path("skipped").isBoolean() && data.path("skipped").booleanValue()
                && state.effects().values().stream().noneMatch(effect -> Long.valueOf(call.callSeq()).equals(effect.toolCallSeq()));
        require(skipped || approval == null || approval.status() == DecisionSnapshot.Status.CONSUMED
                || approval.status() == DecisionSnapshot.Status.REJECTED
                || approval.status() == DecisionSnapshot.Status.EXPIRED, "工具结果前必须完成审批处理");
        require(state.effects().values().stream().noneMatch(effect -> id.equals(effect.toolUseId()) && !effect.settled()),
                "工具结果前须先结算副作用");
        return TurnReducer.changeStep(state, step.withCall(id, new Call(call.name(), call.callSeq(), event.seq())), null);
    }

    static LedgerState intent(LedgerState state, Event event, JsonNode data) {
        TurnReducer.current(state);
        String id = text(data, EFFECT_ID);
        require(!state.effects().containsKey(id), "副作用标识不可重用");
        String toolUseId = optionalText(data, TOOL_USE_ID);
        Long callSeq = toolUseId == null ? null : authorizeEffect(state, toolUseId);
        // 只有追加后才会看到 intent，因此 settled 不可能越过前置意图。
        return state.effect(id, new Effect(event.seq(), toolUseId, callSeq, null));
    }

    static LedgerState settled(LedgerState state, Event event, JsonNode data) {
        TurnReducer.current(state);
        String id = text(data, EFFECT_ID);
        Effect effect = state.effects().get(id);
        require(effect != null && !effect.settled(), "副作用没有待结算的对应意图");
        String toolUseId = optionalText(data, TOOL_USE_ID);
        require(toolUseId == null || toolUseId.equals(effect.toolUseId()), "结算事件引用了不同的工具调用");
        require(event.sourceEventSeqs().isEmpty() || event.sourceEventSeqs().contains(effect.intentSeq()),
                "结算事件来源未包含对应的副作用意图");
        return state.effect(id, new Effect(effect.intentSeq(), effect.toolUseId(), effect.toolCallSeq(), event.seq()));
    }

    private static long authorizeEffect(LedgerState state, String toolUseId) {
        Call call = pendingCall(TurnReducer.step(state), toolUseId);
        DecisionSnapshot approval = state.approvalFor(TurnReducer.current(state).number(), toolUseId);
        require(approval == null || approval.request().kind() == DecisionSnapshot.Kind.TOOL_APPROVAL,
                "本人提问不得授权副作用");
        require(approval == null || approval.status() == DecisionSnapshot.Status.CONSUMED, "获批工具必须先消费审批决定");
        require(state.effects().values().stream().noneMatch(effect -> Long.valueOf(call.callSeq()).equals(effect.toolCallSeq())),
                "同一工具调用不可换用新幂等键重发");
        return call.callSeq();
    }

    private static Call pendingCall(Step step, String id) {
        Call call = step.calls().get(id);
        require(call != null && !call.completed(), "工具调用不存在或已完成");
        return call;
    }
}
