package com.company.hrms.astra.ledger;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static com.company.hrms.astra.ledger.DecisionReducerTest.decision;
import static com.company.hrms.astra.ledger.LedgerTestEvents.*;
import static com.company.hrms.astra.ledger.ReducerTest.assertRelation;
import static com.company.hrms.astra.protocol.EventTypes.*;
import static org.assertj.core.api.Assertions.assertThatCode;

class OpStateVerifierTest {

    @Test
    void validatesPresenceSequenceAndPinnedCoordinates() {
        var idle = fold(start());
        var active = fold(start(), turn(), step());
        ObjectNode checkpoint = op("model", 1);

        assertThatCode(() -> OpStateVerifier.verifyOpCells(idle)).doesNotThrowAnyException();
        assertRelation(() -> OpStateVerifier.verifyOpCells(idle, cell(1, checkpoint)));
        assertRelation(() -> OpStateVerifier.verifyOpCells(active));
        assertRelation(() -> OpStateVerifier.verifyOpCells(active, cell(4, checkpoint)));
        assertRelation(() -> OpStateVerifier.verifyOpCells(active, cell(3, checkpoint.deepCopy().put("turn", 2))));
        assertRelation(() -> OpStateVerifier.verifyOpCells(active, cell(3, checkpoint.deepCopy().put("step", 0))));
        assertRelation(() -> OpStateVerifier.verifyOpCells(active,
                cell(3, checkpoint.deepCopy().put("pinnedAgentRevision", 4))));
        var written = Reducer.reduce(active, register(event(4, OP_MARK, checkpoint), TurnReducer.OP_CELL));
        assertThatCode(() -> OpStateVerifier.verifyOpCells(written)).doesNotThrowAnyException();
    }

    @Test
    void rejectsProviderModelOrStreamingChangesBeforeAppend() {
        var pin = json().put("modelProvider", "deepseek").put("model", "locked").put("streamingEnabled", true);
        var turn = pin.deepCopy().put("turn", 1).put("agentRevision", 3);
        var active = fold(start(), event(2, TURN_START, turn), step());
        var op = op("model", 1);
        op.set("modelPin", pin);
        assertThatCode(() -> OpStateVerifier.verifyOpCells(active, cell(3, op))).doesNotThrowAnyException();
        for (var invalid : java.util.List.of(pin.deepCopy().put("modelProvider", "other"),
                pin.deepCopy().put("model", "other"), pin.deepCopy().put("streamingEnabled", false))) {
            op.set("modelPin", invalid);
            assertRelation(() -> OpStateVerifier.verifyOpCells(active, cell(3, op)));
            assertRelation(() -> Reducer.reduce(active, event(4, REQUEST_HEADER, invalid.put("agentRevision", 3))));
            assertRelation(() -> Reducer.reduce(active, event(4, COST_LEDGER, invalid)));
        }
    }

    @Test
    void checksAwaitingApprovalOrderedBatchAndCompletedCalls() {
        var state = fold(start(), turn(), step(), call(4), decision(5, 1, "PENDING"));
        var pending = tools("awaiting_approval", "dec_1");
        assertThatCode(() -> OpStateVerifier.verifyOpCells(state, cell(5, pending))).doesNotThrowAnyException();
        assertRelation(() -> OpStateVerifier.verifyOpCells(state, cell(5, op("model", 1))));
        assertRelation(() -> OpStateVerifier.verifyOpCells(state, cell(5, tools("pending", null))));
        assertRelation(() -> OpStateVerifier.verifyOpCells(state, cell(5, tools("awaiting_approval", "dec_wrong"))));

        var completed = fold(start(), turn(), step(), call(4),
                event(5, TOOL_RESULT, json().put("toolUseId", "call_1")));
        assertThatCode(() -> OpStateVerifier.verifyOpCells(completed, cell(5, tools("completed", null))))
                .doesNotThrowAnyException();
        assertRelation(() -> OpStateVerifier.verifyOpCells(completed, cell(5, tools("pending", null))));
    }

    static ObjectNode op(String phase, int step) {
        var value = json().put("turn", 1).put("step", step).put("pinnedAgentRevision", 3).put("taint", false);
        value.putObject("control").put("status", "running");
        value.putObject("phase").put("kind", phase);
        return value;
    }

    private static ObjectNode tools(String status, String decisionId) {
        var value = op("tools", 1);
        var phase = (ObjectNode) value.get("phase");
        var call = phase.putObject("batch").putArray("calls").addObject();
        call.put("toolUseId", "call_1").put("name", "hr_leave_apply").put("status", status);
        if (decisionId != null) {
            call.put("decisionId", decisionId);
        }
        return value;
    }

    private static RegisterCell cell(long seq, ObjectNode node) {
        return new RegisterCell(seq, node, Instant.EPOCH);
    }
}
