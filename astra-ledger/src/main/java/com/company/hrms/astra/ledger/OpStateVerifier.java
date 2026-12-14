package com.company.hrms.astra.ledger;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.protocol.OpState;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.util.Map;

import static com.company.hrms.astra.ledger.LedgerFields.require;

/** 冷恢复和批量预演时核对程序计数器与账本折叠结果。 */
public final class OpStateVerifier {

    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .build();

    private OpStateVerifier() {
    }

    public static void verifyOpCells(LedgerState ledger) {
        verifyOpCells(ledger, ledger.registers().get(TurnReducer.OP_CELL));
    }

    public static void verifyOpCells(LedgerState ledger, RegisterCell cell) {
        require(cell == null || cell.seq() <= ledger.lastSeq(), "程序计数器序号晚于账本");
        JsonNode value = cell == null ? null : cell.value();
        var turn = ledger.openTurn();
        if (turn == null) {
            require(value == null || value.isNull(), "无打开回合时程序计数器必须为空");
            return;
        }
        require(value != null && value.isObject(), "打开的回合缺少程序计数器");
        OpState op = decode(value, cell.seq());
        require(op.turn() == turn.number() && op.step() == turn.lastStep()
                && op.pinnedAgentRevision() == turn.agentRevision(), "程序计数器回合、步骤或锁定版本错位");
        // 直接核对原始节点，阻止 Jackson 将缺失、字符串或数值开关强制转换后误判相等。
        if (turn.modelPin() != null) {
            require(turn.modelPin().fields().equals(value.path("modelPin")), "程序计数器与回合锁定模型错位");
        } else {
            require(op.modelPin() == null, "旧回合不能中途切换模型");
        }
        require(op.taint() == ledger.taint(), "程序计数器 taint 与账本不一致");
        verifyBatch(ledger, op);
    }

    private static OpState decode(JsonNode value, long seq) {
        require(value.path("step").isIntegralNumber() && value.path("taint").isBoolean(), "程序计数器缺少字段");
        try {
            return JSON.treeToValue(value, OpState.class);
        } catch (JsonProcessingException cause) {
            throw new AstraException(ErrorCode.E_RELATION, "程序计数器格式无效", Map.of("seq", seq), cause);
        }
    }

    private static void verifyBatch(LedgerState ledger, OpState op) {
        var turn = ledger.openTurn();
        var step = turn.openStep();
        if (op.phase().kind() != OpState.PhaseKind.TOOLS) {
            require(step == null || !step.hasPendingCalls(), "未完成的工具批次必须保持工具阶段");
            return;
        }
        var batch = op.phase().batch().calls();
        require(step != null && step.calls().size() == batch.size(), "程序计数器工具批次与账本不一致");
        var entries = step.calls().entrySet().iterator();
        for (OpState.ToolCall projected : batch) {
            var entry = entries.next();
            var call = entry.getValue();
            require(entry.getKey().equals(projected.toolUseId()) && call.name().equals(projected.name()),
                    "工具标识、名称或批次顺序与账本不一致");
            verifyCall(ledger, projected, call);
        }
    }

    private static void verifyCall(LedgerState ledger, OpState.ToolCall projected, LedgerState.Call call) {
        var approval = ledger.approvalFor(ledger.openTurn().number(), projected.toolUseId());
        if (projected.decisionId() != null) {
            require(approval != null && approval.request().decisionId().equals(projected.decisionId()), "审批引用错位");
        }
        OpState.ToolStatus expected = OpState.ToolStatus.PENDING;
        if (call.completed()) {
            expected = OpState.ToolStatus.COMPLETED;
        } else if (approval != null && approval.status() == DecisionSnapshot.Status.PENDING) {
            expected = OpState.ToolStatus.AWAITING_APPROVAL;
        }
        require(projected.status() == expected, "工具调用的程序计数器状态与账本不一致");
    }
}
