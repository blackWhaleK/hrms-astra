package com.company.hrms.astra.protocol;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProtocolRecordsTest {

    private static final ObjectMapper JSON = new ObjectMapper().registerModule(new JavaTimeModule());
    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

    @Test
    void snapshotsDoNotShareMutableEventDataOrRoles() {
        var roles = new ArrayList<>(List.of("EMPLOYEE"));
        var sourceSeqs = new ArrayList<>(List.of(1L));
        var data = NODES.objectNode();
        data.putObject("nested").put("value", 1);
        var details = NODES.objectNode().put("amount", 5000);
        Actor actor = new Actor("RL000001", "测试员工", null, null, roles);
        Event event = event(data, details, sourceSeqs, actor);

        roles.clear();
        sourceSeqs.clear();
        ((ObjectNode) data.get("nested")).put("value", 2);
        ((ObjectNode) event.data().get("nested")).put("value", 3);
        details.put("amount", 0);
        ((ObjectNode) event.uiDetails()).put("amount", 0);

        assertThat(event.data().at("/nested/value").asInt()).isEqualTo(1);
        assertThat(event.uiDetails().get("amount").asInt()).isEqualTo(5000);
        assertThat(event.actor().roles()).containsExactly("EMPLOYEE");
        assertThat(event.sourceEventSeqs()).containsExactly(1L);
    }

    @Test
    void genericJsonAndToStringDoNotExposeUiDetails() throws Exception {
        JsonNode details = NODES.objectNode().put("amount", 52219);
        Event event = event(NODES.objectNode(), details, List.of(), actor());

        String json = JSON.writeValueAsString(event);

        assertThat(json).contains("\"rlzy_id\":\"RL000001\"").doesNotContain("uiDetails", "52219");
        assertThat(event.toString()).doesNotContain("uiDetails", "52219");
        assertThat(JSON.readValue(json, Event.class).actor()).isEqualTo(actor());
    }

    @Test
    void rejectsInvalidActorAndEventValuesWithStructuredError() {
        assertRelation(() -> new Actor(" ", "测试员工", null, null, List.of()), "rlzy_id");
        assertRelation(() -> event(NODES.objectNode(), null, List.of(0L), actor()), "sourceEventSeqs");
        assertRelation(() -> event(NODES.pojoNode(new ArrayList<>()), null, List.of(), actor()), "data");
    }

    @Test
    void roundTripsOpStateFromTheSpecification() throws Exception {
        String example = """
                {"turn":3,"step":2,"pinnedAgentRevision":5,"control":{"status":"running"},"taint":true,
                 "phase":{"kind":"tools","batch":{"calls":[
                   {"toolUseId":"call_01","name":"hr_leave_balance","status":"completed"},
                   {"toolUseId":"call_02","name":"hr_leave_apply","status":"awaiting_approval","decisionId":"dec_99"}
                 ]}}}
                """;

        OpState opState = JSON.readValue(example, OpState.class);

        assertThat(opState.pinnedAgentRevision()).isEqualTo(5);
        assertThat(opState.phase().batch().calls()).extracting(OpState.ToolCall::status)
                .containsExactly(OpState.ToolStatus.COMPLETED, OpState.ToolStatus.AWAITING_APPROVAL);
        JsonNode serialized = JSON.valueToTree(opState);
        assertThat(serialized).isEqualTo(JSON.readTree(example));
    }

    @Test
    void rejectsInvalidOpStateAndProtectsTheToolBatchSnapshot() {
        var control = new OpState.Control(OpState.ControlStatus.CANCEL_REQUESTED);
        var checkpoint = new OpState.Phase(OpState.PhaseKind.CHECKPOINT, null);
        var call = new OpState.ToolCall("call_01", "hr_leave_apply", OpState.ToolStatus.PENDING, null);
        var calls = new ArrayList<>(List.of(call));
        var batch = new OpState.ToolBatch(calls);
        calls.clear();

        assertThat(batch.calls()).containsExactly(call);
        assertRelation(() -> new OpState(1, 0, 0, control, false, checkpoint), "pinnedAgentRevision");
        assertRelation(() -> new OpState.Phase(OpState.PhaseKind.TOOLS, null), "phase.batch");
        assertRelation(() -> new OpState.ToolBatch(List.of(call, call)), "toolUseId");
        assertRelation(() -> new OpState.ToolCall("call_01", "hr_leave_apply",
                OpState.ToolStatus.AWAITING_APPROVAL, null), "decisionId");
    }

    @Test
    void preservesTheOriginalCauseAndCopiesExceptionDetails() {
        var cause = new IllegalArgumentException("底层原因");
        var details = new HashMap<String, Object>(Map.of("seq", 2L));
        var failure = new AstraException(ErrorCode.E_LEDGER_INTEGRITY, "事件摘要无效", details, cause);
        details.clear();

        assertThat(failure.getCause()).isSameAs(cause);
        assertThat(failure.detail()).containsEntry("seq", 2L);
    }

    @Test
    void unknownEventErrorSupportsMissingDiagnosticsAndTheShortConstructor() {
        var simple = new AstraException(ErrorCode.E_UNKNOWN_EVENT, "未知事件");
        var cause = new IllegalArgumentException("事件解析失败");
        var detailed = new AstraException(ErrorCode.E_UNKNOWN_EVENT, "未知事件", null, cause);

        assertThat(simple.code().name()).isEqualTo("E_UNKNOWN_EVENT");
        assertThat(simple.detail()).isEmpty();
        assertThat(detailed.detail()).isEmpty();
        assertThat(detailed.getCause()).isSameAs(cause);
    }

    @Test
    void snapshotsNullableDiagnosticsInOrderAndRejectsNullKeys() {
        var detail = new LinkedHashMap<String, Object>();
        detail.put("seq", 2L);
        detail.put("previousDigest", null);
        var failure = new AstraException(ErrorCode.E_LEDGER_INTEGRITY, "摘要不匹配", detail);
        detail.put("previousDigest", "changed");

        assertThat(failure.detail().keySet()).containsExactly("seq", "previousDigest");
        assertThat(failure.detail()).containsEntry("previousDigest", null);
        assertThatThrownBy(() -> failure.detail().put("seq", 3L))
                .isInstanceOf(UnsupportedOperationException.class);
        detail.put(null, 3L);
        assertThatThrownBy(() -> new AstraException(ErrorCode.E_LEDGER_INTEGRITY, "摘要不匹配", detail))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void rejectsNullAndBlankRolesWithTheSameBusinessError() {
        assertRelation(() -> new Actor("RL000001", "测试员工", null, null, null), "roles");
        assertRelation(() -> new Actor("RL000001", "测试员工", null, null,
                Arrays.asList("EMPLOYEE", null)), "roles");
        assertRelation(() -> new Actor("RL000001", "测试员工", null, null, List.of(" ")), "roles");
    }

    private static Actor actor() {
        return new Actor("RL000001", "测试员工", null, null, List.of("EMPLOYEE"));
    }

    private static Event event(JsonNode data, JsonNode details, List<Long> sourceSeqs, Actor actor) {
        return new Event("session_01", 2, EventTypes.TOOL_RESULT, Event.MAIN_LANE, Origin.TOOL,
                Trust.UNTRUSTED, null, null, sourceSeqs, false, data, details, actor, Instant.EPOCH);
    }

    private static void assertRelation(Runnable operation, String field) {
        assertThatThrownBy(operation::run).isInstanceOfSatisfying(AstraException.class, failure -> {
            assertThat(failure.code()).isEqualTo(ErrorCode.E_RELATION);
            assertThat(failure.detail()).containsEntry("field", field);
        });
    }
}
