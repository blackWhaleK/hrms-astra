package com.company.hrms.astra.ledger;

import com.company.hrms.astra.protocol.Event;
import com.company.hrms.astra.protocol.ModelPin;
import com.company.hrms.astra.protocol.Trust;

import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** 纯账本折叠快照，状态集合不可变，可安全共享给存储与投影器。 */
public record LedgerState(
        String sessionKey,
        long lastSeq,
        int lastTurn,
        Turn openTurn,
        Turn parkedTurn,
        boolean taint,
        Map<String, Effect> effects,
        Map<RegisterCell.Key, RegisterCell> registers,
        Map<String, DecisionSnapshot> decisions
) {
    public LedgerState {
        LedgerFields.require(sessionKey != null && !sessionKey.isBlank(), "sessionKey 无效");
        LedgerFields.require(lastSeq >= 0 && lastTurn >= 0, "账本位置无效");
        effects = Map.copyOf(effects);
        registers = Map.copyOf(registers);
        decisions = Map.copyOf(decisions);
    }

    public static LedgerState empty(String sessionKey) {
        return new LedgerState(sessionKey, 0, 0, null, null, false, Map.of(), Map.of(), Map.of());
    }

    LedgerState advance(Event event) {
        return new LedgerState(sessionKey, event.seq(), lastTurn, openTurn, parkedTurn,
                taint || event.trust() == Trust.UNTRUSTED, effects, registers, decisions);
    }

    LedgerState turn(int number, Turn open, Turn parked) {
        return new LedgerState(sessionKey, lastSeq, number, open, parked, taint, effects, registers, decisions);
    }

    LedgerState effect(String effectId, Effect effect) {
        var updated = new LinkedHashMap<>(effects);
        updated.put(effectId, effect);
        return new LedgerState(sessionKey, lastSeq, lastTurn, openTurn, parkedTurn, taint, updated, registers, decisions);
    }

    LedgerState register(RegisterCell.Key key, RegisterCell cell) {
        var updated = new LinkedHashMap<>(registers);
        if (cell == null) {
            updated.remove(key);
        } else {
            updated.put(key, cell);
        }
        return new LedgerState(sessionKey, lastSeq, lastTurn, openTurn, parkedTurn, taint, effects, updated, decisions);
    }

    LedgerState decision(DecisionSnapshot decision) {
        var updated = new LinkedHashMap<>(decisions);
        updated.put(decision.request().decisionId(), decision);
        return new LedgerState(sessionKey, lastSeq, lastTurn, openTurn, parkedTurn, taint, effects, registers, updated);
    }

    DecisionSnapshot approvalFor(int turn, String toolUseId) {
        for (DecisionSnapshot decision : decisions.values()) {
            var request = decision.request();
            if (request.kind() != DecisionSnapshot.Kind.UNKNOWN_OUTCOME && request.turn() == turn
                    && request.toolUseId().equals(toolUseId)) {
                return decision;
            }
        }
        return null;
    }

    /** 锁定当前回合版本，并在审批挂起时保存待恢复步骤。 */
    public record Turn(int number, int agentRevision, int lastStep, Step openStep, Step suspendedStep,
                       Set<String> toolUseIds, boolean resuming, ModelPin modelPin) {
        public Turn {
            toolUseIds = Set.copyOf(toolUseIds);
        }

        Turn withStep(Step open, Step suspended) {
            int number = open == null ? lastStep : open.number();
            return new Turn(this.number, agentRevision, number, open, suspended, toolUseIds, false, modelPin);
        }

        Turn forResume() {
            return new Turn(number, agentRevision, lastStep, null, suspendedStep, toolUseIds, true, modelPin);
        }

        Turn withCall(String toolUseId, Call call) {
            var updated = new HashSet<>(toolUseIds);
            updated.add(toolUseId);
            return new Turn(number, agentRevision, lastStep, openStep.withCall(toolUseId, call), null, updated, false, modelPin);
        }
    }

    /** 保存当前步骤及模型工具调用顺序，供程序计数器对齐。 */
    public record Step(int number, Map<String, Call> calls) {
        public Step {
            calls = Collections.unmodifiableMap(new LinkedHashMap<>(calls));
        }

        boolean hasPendingCalls() {
            return calls.values().stream().anyMatch(call -> !call.completed());
        }

        Step withCall(String toolUseId, Call call) {
            var updated = new LinkedHashMap<>(calls);
            updated.put(toolUseId, call);
            return new Step(number, updated);
        }
    }

    /** 工具调用的账本因果位置，结果仅可闭合一次。 */
    public record Call(String name, long callSeq, Long resultSeq) {
        public boolean completed() {
            return resultSeq != null;
        }
    }

    /** 副作用意图保留至会话结束，以防幂等键被重用。 */
    public record Effect(long intentSeq, String toolUseId, Long toolCallSeq, Long settledSeq) {
        public boolean settled() {
            return settledSeq != null;
        }
    }
}
