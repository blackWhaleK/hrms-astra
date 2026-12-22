package com.company.hrms.astra.spi.tool;

import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.protocol.Trust;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ToolContractsTest {
    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String READ_TOOL = "hr_leave_records";

    @Test
    void rejectsInconsistentExecutionFlagsAndInvalidMetadata() {
        assertInvalid(() -> readOnlyWithEffects(true, false), "destructive");
        assertInvalid(() -> readOnlyWithEffects(false, true), "outward");
        assertInvalid(() -> meta(false, ReplayPolicy.SAFE, Set.of()), "replay");
        assertInvalid(() -> meta(true, ReplayPolicy.SAFE, Set.of(READ_TOOL)), "verifiesTools");
        assertInvalid(() -> meta(false, ReplayPolicy.NEVER, Set.of("bad name")), "verifiesTools");
        assertInvalid(() -> new ToolMeta(true, false, false, ReplayPolicy.SAFE, Sensitivity.L1,
                Set.of(" "), Set.of(), DeferLoading.AUTO, 2), "requiredRoles");
        assertInvalid(() -> new ToolMeta(true, false, false, ReplayPolicy.SAFE, Sensitivity.L1,
                Set.of(), Set.of(), DeferLoading.AUTO, 0), "invalidArgumentLimit");
    }

    @Test
    void infersOldSnapshotsAndRejectsUnsafeLocalPolicies() throws Exception {
        for (var original : List.of(meta(true, ReplayPolicy.SAFE, Set.of()), meta(false, ReplayPolicy.NEVER, Set.of()))) {
            ObjectNode legacy = JSON.valueToTree(original);
            legacy.remove("effectKind");
            assertThat(JSON.treeToValue(legacy, ToolMeta.class)).isEqualTo(original);
        }
        assertInvalid(() -> new ToolMeta(false, false, false, ReplayPolicy.NEVER, Sensitivity.L2,
                Set.of(), Set.of(), DeferLoading.AUTO, 2, ToolMeta.EffectKind.LOCAL), "replay");
        assertInvalid(() -> new ToolMeta(true, false, false, ReplayPolicy.SAFE, Sensitivity.L2,
                Set.of(), Set.of(), DeferLoading.AUTO, 2, ToolMeta.EffectKind.OUTWARD), "readOnly");
    }

    @Test
    void usesStableImmutableMetadataAndPreservesTriStateJson() throws Exception {
        var roles = new HashSet<>(Set.of("HRBP", "EMPLOYEE"));
        var meta = new ToolMeta(true, false, false, ReplayPolicy.SAFE, Sensitivity.L1,
                roles, Set.of(), DeferLoading.AUTO, ToolMeta.DEFAULT_INVALID_ARGUMENT_LIMIT);
        roles.clear();

        assertThat(meta.requiredRoles()).containsExactly("EMPLOYEE", "HRBP");
        assertThatThrownBy(() -> meta.requiredRoles().add("ADMIN")).isInstanceOf(UnsupportedOperationException.class);
        assertThat(meta.invalidArgumentLimit()).isEqualTo(2);
        assertThat(JSON.writeValueAsString(DeferLoading.DEFERRED)).isEqualTo("true");
        assertThat(JSON.readValue("false", DeferLoading.class)).isEqualTo(DeferLoading.EAGER);
        assertThat(JSON.readValue(JSON.writeValueAsString(meta), ToolMeta.class)).isEqualTo(meta);
        assertThatThrownBy(() -> JSON.readValue("\"false\"", DeferLoading.class))
                .hasRootCauseInstanceOf(AstraException.class);
    }

    @Test
    void validatesVerificationLinksInTheCombinedCatalog() {
        ToolDef writer = def("hr_leave_apply", meta(false, ReplayPolicy.IDEMPOTENT, Set.of(READ_TOOL)));
        ToolDef reader = def(READ_TOOL, meta(true, ReplayPolicy.SAFE, Set.of()));
        ToolDef otherWriter = def(READ_TOOL, meta(false, ReplayPolicy.NEVER, Set.of()));

        assertThat(new ToolCatalog(List.of(writer, reader)).tools()).containsEntry(READ_TOOL, reader);
        assertInvalid(() -> new ToolCatalog(List.of(writer)), "verifiesTools");
        assertInvalid(() -> new ToolCatalog(List.of(writer, otherWriter)), "verifiesTools");
        assertInvalid(() -> new ToolCatalog(List.of(reader, reader)), "tools.name");
        assertInvalid(() -> def(READ_TOOL, meta(false, ReplayPolicy.IDEMPOTENT, Set.of(READ_TOOL))),
                "verifiesTools");
    }

    @Test
    void sharesOnlyTheToolSchemaWithTheModelAndCopiesMutableArguments() throws Exception {
        ObjectNode input = NODES.objectNode().put("type", "object");
        ToolSchema schema = new ToolSchema(READ_TOOL, "查休假", input);
        var invocation = new ToolInvocation("session_01", new Actor("RL000001", "测试员工", null, null, List.of()),
                "call_1", input, null);
        input.removeAll();
        ((ObjectNode) schema.inputSchema()).removeAll();
        ((ObjectNode) invocation.arguments()).removeAll();

        assertThat(schema.inputSchema().get("type").asText()).isEqualTo("object");
        assertThat(invocation.arguments().get("type").asText()).isEqualTo("object");
        assertThat(JSON.writeValueAsString(schema)).doesNotContain("handler", "meta");
        assertInvalid(() -> new ToolSchema("bad name", "查休假", input), "name");
        assertInvalid(() -> new ToolSchema(READ_TOOL, "查休假", NODES.arrayNode()), "inputSchema");
    }

    @Test
    void onlyAcceptsTheFixedModelSummaryForL4Results() throws Exception {
        ObjectNode details = NODES.objectNode().put("amount", 51234);
        var metadata = new ToolMeta(true, false, false, ReplayPolicy.SAFE, Sensitivity.L4,
                Set.of(), Set.of(), DeferLoading.AUTO, 2);
        var schema = new ToolSchema("hr_payslip", "查询工资条", NODES.objectNode());
        var safe = new ToolDef(schema, metadata, call -> ToolResult.confidential(details));
        var unsafe = new ToolDef(schema, metadata, call -> new ToolResult("51234", Trust.TRUSTED, details));
        var invocation = new ToolInvocation("session_01", new Actor("RL000001", "测试员工", null, null, List.of()),
                "call_1", NODES.objectNode(), null);

        ToolResult result = safe.handler().execute(invocation);

        assertThat(result.summaryText()).isEqualTo(ToolResult.CONFIDENTIAL_SUMMARY);
        assertThat(result.uiDetails().get("amount").asInt()).isEqualTo(51234);
        assertThat(JSON.writeValueAsString(result)).doesNotContain("51234", "uiDetails");
        assertThat(result.toString()).doesNotContain("51234");
        assertInvalid(() -> unsafe.handler().execute(invocation), "result");
    }

    @Test
    void acceptsOnlyTheFixedL4EmptyResultWithoutACard() throws Exception {
        var metadata = new ToolMeta(true, false, false, ReplayPolicy.SAFE, Sensitivity.L4,
                Set.of(), Set.of(), DeferLoading.AUTO, 2);
        var schema = new ToolSchema("hr_payslip", "查询工资条", NODES.objectNode());
        var safe = new ToolDef(schema, metadata, call -> ToolResult.confidentialEmpty());
        var invocation = new ToolInvocation("session_01", new Actor("RL000001", "测试员工", null, null, List.of()),
                "call_1", NODES.objectNode(), null);
        var empty = safe.handler().execute(invocation);

        assertThat(empty.summaryText()).isEqualTo("未查询到对应的受保护明细记录。");
        assertThat(empty.uiDetails()).isNull();
        assertThat(JSON.writeValueAsString(empty)).doesNotContain("uiDetails");
        for (ToolResult invalid : List.of(
                new ToolResult(ToolResult.CONFIDENTIAL_EMPTY_SUMMARY, Trust.TRUSTED, NODES.objectNode()),
                new ToolResult(ToolResult.CONFIDENTIAL_SUMMARY, Trust.TRUSTED, null),
                new ToolResult("发薪 51234", Trust.TRUSTED, null))) {
            var unsafe = new ToolDef(schema, metadata, call -> invalid);
            assertInvalid(() -> unsafe.handler().execute(invocation), "result");
        }
    }

    private static ToolMeta meta(boolean readOnly, ReplayPolicy replay, Set<String> verifiers) {
        return new ToolMeta(readOnly, false, !readOnly, replay, Sensitivity.L1,
                Set.of(), verifiers, DeferLoading.AUTO, ToolMeta.DEFAULT_INVALID_ARGUMENT_LIMIT);
    }

    private static ToolMeta readOnlyWithEffects(boolean destructive, boolean outward) {
        return new ToolMeta(true, destructive, outward, ReplayPolicy.SAFE, Sensitivity.L1,
                Set.of(), Set.of(), DeferLoading.AUTO, ToolMeta.DEFAULT_INVALID_ARGUMENT_LIMIT);
    }

    private static ToolDef def(String name, ToolMeta metadata) {
        return new ToolDef(new ToolSchema(name, name, NODES.objectNode()), metadata,
                invocation -> new ToolResult("结果", Trust.TRUSTED, null));
    }

    private static void assertInvalid(Runnable action, String field) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(AstraException.class, error -> {
            assertThat(error.code()).isEqualTo(ErrorCode.E_RELATION);
            assertThat(error.detail()).containsEntry("field", field);
        });
    }
}
