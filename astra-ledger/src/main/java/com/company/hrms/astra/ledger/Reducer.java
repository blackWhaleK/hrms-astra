package com.company.hrms.astra.ledger;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.protocol.Event;
import com.company.hrms.astra.protocol.OpState;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.Map;
import java.util.Objects;

import static com.company.hrms.astra.ledger.LedgerFields.*;
import static com.company.hrms.astra.protocol.EventTypes.*;

/** 纯函数事件折叠入口。成功返回新快照，失败时保留输入快照供重试或审计。 */
public final class Reducer {

    private Reducer() {
    }

    public static LedgerState reduce(LedgerState previous, Event event) {
        require(previous != null && event != null, "账本状态或事件缺失");
        validatePosition(previous, event);
        LedgerState next = apply(previous, event);
        return next.advance(event);
    }

    private static void validatePosition(LedgerState state, Event event) {
        require(state.sessionKey().equals(event.sessionKey()), "事件所属会话不匹配");
        require(state.lastSeq() != Long.MAX_VALUE && event.seq() == state.lastSeq() + 1, "账本事件序号不连续");
        require((event.seq() == 1) == SESSION_START.equals(event.type()), "session/start 必须且只能是首事件");
        for (long sourceSeq : event.sourceEventSeqs()) {
            require(sourceSeq < event.seq(), "事件来源必须指向已经追加的事件");
        }
    }

    private static LedgerState apply(LedgerState state, Event event) {
        JsonNode data = event.data();
        return switch (event.type()) {
            case TURN_START -> TurnReducer.start(state, data);
            case TURN_END -> TurnReducer.end(state, data);
            case STEP_START -> TurnReducer.startStep(state, data);
            case STEP_END -> TurnReducer.endStep(state, data);
            case TOOL_CALL -> EffectReducer.call(state, event, data);
            case TOOL_RESULT -> EffectReducer.result(state, event, data);
            case EFFECT_INTENT -> EffectReducer.intent(state, event, data);
            case EFFECT_SETTLED -> EffectReducer.settled(state, event, data);
            case TURN_REVISION_PIN -> TurnReducer.validatePin(state, data);
            case OP_MARK -> writeOpCell(state, event);
            case USER_MESSAGE, REQUEST_HEADER, REQUEST_SENT, ASSISTANT_MESSAGE -> message(state, event, data);
            case DECISION_STATE -> applyDecision(state, event);
            case COST_LEDGER -> {
                TurnReducer.verifyModel(state.openTurn(), data);
                yield writeRegister(state, event);
            }
            case INBOX -> {
                if (data.path("rejected").booleanValue()) {
                    // 拒绝只能消费同一条待认领命令，防止伪造审计记录或留下可重复调度的输入。
                    var cell = state.registers().get(new RegisterCell.Key(INBOX, event.registerKey()));
                    require(cell != null && cell.value().path("pending").booleanValue()
                            && data.path("pending").isBoolean() && !data.path("pending").booleanValue()
                            && text(data, "commandId").equals(text(cell.value(), "commandId"))
                            && Objects.equals(optionalText(data, "requestedModelProvider"),
                                    optionalText(cell.value(), "modelProvider"))
                            && ErrorCode.E_SEAM_MISSING.name().equals(text(data, "errorCode")), "档位拒绝记录无效");
                }
                yield writeRegister(state, event);
            }
            case BUDGET_STATE, UNCERTAIN_EFFECT_FENCE, TOOL_ARGUMENT_RECOVERY,
                    COMPACTION_SUMMARY -> writeRegister(state, event);
            case SESSION_START -> state;
            default -> unknown(state, event);
        };
    }

    private static LedgerState message(LedgerState state, Event event, JsonNode data) {
        if (USER_MESSAGE.equals(event.type())) {
            require(state.parkedTurn() == null, "挂起回合的输入必须先入 inbox");
        } else {
            TurnReducer.step(state);
        }
        var turn = state.openTurn();
        if (turn != null) {
            var step = turn.openStep();
            require(turn.suspendedStep() == null && (step == null || !step.hasPendingCalls()),
                    "工具批次未闭合，不能插入消息或发起模型请求");
        }
        if (REQUEST_HEADER.equals(event.type())) {
            TurnReducer.verifyModel(turn, data);
            require(positiveInt(data, AGENT_REVISION) == turn.agentRevision(), "推理请求版本与回合锁定版本不一致");
        }
        return state;
    }

    private static LedgerState applyDecision(LedgerState state, Event event) {
        require(event.registerKey() != null, "决策事件缺少寄存器键");
        var previous = state.decisions().get(event.registerKey());
        var decision = DecisionReducer.reduce(previous, event);
        var request = decision.request();
        if (request.kind() != DecisionSnapshot.Kind.UNKNOWN_OUTCOME
                && (previous == null || decision.status() == DecisionSnapshot.Status.CONSUMED)) {
            var turn = TurnReducer.current(state);
            var call = TurnReducer.step(state).calls().get(request.toolUseId());
            require(turn.number() == request.turn() && turn.agentRevision() == request.pinnedAgentRevision()
                    && call != null && !call.completed() && call.name().equals(request.toolName()),
                    "审批请求或消费必须对应打开步骤中的工具调用");
            require(previous != null || state.approvalFor(turn.number(), request.toolUseId()) == null,
                    "工具调用不可重复提交审批");
        }
        return writeRegister(state.decision(decision), event);
    }

    private static LedgerState writeOpCell(LedgerState state, Event event) {
        TurnReducer.current(state);
        require(OpState.REGISTER.equals(event.register()) && OpState.REGISTER_KEY.equals(event.registerKey()),
                "op-mark 必须写入主道程序计数器");
        return writeRegister(state, event);
    }

    private static LedgerState writeRegister(LedgerState state, Event event) {
        if (event.register() == null && event.registerKey() == null) {
            return state;
        }
        require(!OpState.REGISTER.equals(event.register()) || OP_MARK.equals(event.type()), "程序计数器只能由 op-mark 写入");
        var key = new RegisterCell.Key(event.register(), event.registerKey());
        return state.register(key, new RegisterCell(event.seq(), event.data(), event.at()));
    }

    private static LedgerState unknown(LedgerState state, Event event) {
        if (event.ignorable()) {
            return state;
        }
        throw new AstraException(ErrorCode.E_UNKNOWN_EVENT, "未知且不可忽略的事件",
                Map.of("seq", event.seq(), "type", event.type()));
    }
}
