package com.company.hrms.astra.testkit;

import com.company.hrms.astra.core.InboxManager;
import com.company.hrms.astra.core.SessionRuntime.Reconciliation;
import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.ledger.DecisionSnapshot.ReconciliationOutcome;
import com.company.hrms.astra.ledger.DecisionSnapshot;
import com.company.hrms.astra.spi.loop.StepOutcome;
import com.company.hrms.astra.spi.model.ModelMessage;
import com.company.hrms.astra.spi.model.ModelResponse;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.company.hrms.astra.protocol.EventTypes.*;
import static com.company.hrms.astra.testkit.RuntimeFixture.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EffectAndHygieneRuntimeTest {
    private static final String DAYS = "{\"days\":1}";

    @Test
    void unknownWriteIsFencedUntilReadVerification() {
        var fixture = new RuntimeFixture(false);
        fixture.gateway.mode(FaultInjectingHrmsGateway.Mode.TIMEOUT_UNKNOWN);
        fixture.enqueue("1", InboxManager.Kind.PROMPT, "请假");
        fixture.model.then(calls(call("a", WRITE, DAYS)));
        fixture.model.then(calls(call("b", WRITE, "{\"target_rlzy_id\":\"RL01\",\"days\":1}")));
        fixture.model.then(calls(call("c", READ, "{}")));
        fixture.model.then(request -> {
            fixture.gateway.mode(FaultInjectingHrmsGateway.Mode.SUCCESS);
            return calls(call("d", WRITE, DAYS));
        });
        fixture.model.then(says("已核验并提交"));
        assertThat(fixture.run()).isEqualTo(StepOutcome.TURN_ENDED);

        assertThat(fixture.gateway.writes()).hasSize(2);
        assertThat(fixture.gateway.lookups()).hasSize(1);
        assertThat(fixture.gateway.lookups().get(0).effectId()).isEqualTo(fixture.gateway.writes().get(0).effectId());
        assertThat(fixture.payloads(TOOL_RESULT).get(1).path("errorCode").asText()).isEqualTo("E_VERIFICATION_REQUIRED");
        assertThat(fixture.payloads(EFFECT_SETTLED)).extracting(data -> data.path("outcome").asText())
                .containsExactly("unknown", "ok");
        assertThat(fixture.payloads(UNCERTAIN_EFFECT_FENCE)).extracting(data -> data.path("pending").asBoolean())
                .containsExactly(true, false);
        assertThat(fixture.runtime.snapshot().state().decisions().values()).anyMatch(decision ->
                decision.request().kind() == DecisionSnapshot.Kind.UNKNOWN_OUTCOME);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void manualReconciliationClearsFenceWithoutReplayingTheUnknownWrite(boolean approve) {
        var fixture = new RuntimeFixture(false);
        fixture.gateway.mode(FaultInjectingHrmsGateway.Mode.TIMEOUT_UNKNOWN);
        fixture.enqueue("1", InboxManager.Kind.PROMPT, "请假");
        fixture.model.then(calls(call("a", WRITE, DAYS)));
        fixture.model.then(says("请等待对账"));
        assertThat(fixture.run()).isEqualTo(StepOutcome.TURN_ENDED);
        var decision = fixture.runtime.snapshot().state().decisions().values().stream()
                .filter(d -> d.request().kind() == DecisionSnapshot.Kind.UNKNOWN_OUTCOME).findFirst().orElseThrow();
        var admin = new Actor("RL03", "管理员", "D1", "部门", List.of("ADMIN"));
        var outcome = approve ? ReconciliationOutcome.CONFIRMED_CREATED : ReconciliationOutcome.CONFIRMED_NOT_CREATED;
        fixture.runtime.reconcile(new Reconciliation(decision.request().decisionId(), admin, outcome,
                decision.revision(), "已核对下游"));
        var answered = fixture.runtime.snapshot().state().decisions().get(decision.request().decisionId());
        assertThat(answered.answer().reason()).isEqualTo("已核对下游");
        assertThat(answered.status()).isEqualTo(approve ? DecisionSnapshot.Status.APPROVED : DecisionSnapshot.Status.REJECTED);
        assertThat(fixture.gateway.writes()).hasSize(1);
        assertThat(fixture.payloads(UNCERTAIN_EFFECT_FENCE).get(1).path("reason").asText())
                .isEqualTo("manual-reconciliation");
        if (!approve) {
            assertEmployeeCanSubmitAgain(fixture);
        }
    }

    private static void assertEmployeeCanSubmitAgain(RuntimeFixture fixture) {
        fixture.gateway.mode(FaultInjectingHrmsGateway.Mode.SUCCESS);
        fixture.enqueue("reapply", InboxManager.Kind.PROMPT, "确认未落单后重新申请");
        fixture.model.then(calls(call("reapply", WRITE, DAYS)));
        fixture.model.then(says("已重新提交"));
        assertThat(fixture.run()).isEqualTo(StepOutcome.TURN_ENDED);
        assertThat(fixture.gateway.writes()).hasSize(2);
        assertThat(fixture.gateway.writes().get(1).effectId()).isNotEqualTo(fixture.gateway.writes().get(0).effectId());
    }

    @Test
    void restartAfterExternalCommitUsesReceiptAndNeverExecutesAgain() {
        var fixture = new RuntimeFixture(false);
        fixture.gateway.mode(FaultInjectingHrmsGateway.Mode.CRASH_AFTER_COMMIT);
        fixture.enqueue("1", InboxManager.Kind.PROMPT, "请假");
        fixture.model.then(calls(call("a", WRITE, DAYS)));
        fixture.model.then(says("已确认结果"));
        assertThatThrownBy(fixture::run).isInstanceOf(FaultInjectingHrmsGateway.SimulatedCrash.class);
        assertThat(fixture.payloads(EFFECT_INTENT)).hasSize(1);
        assertThat(fixture.payloads(EFFECT_SETTLED)).isEmpty();
        fixture.coldRestart();
        assertThat(fixture.run()).isEqualTo(StepOutcome.TURN_ENDED);
        assertThat(fixture.gateway.writes()).hasSize(1);
        assertThat(fixture.gateway.lookups().get(0).effectId()).isEqualTo(fixture.gateway.writes().get(0).effectId());
        assertThat(fixture.payloads(EFFECT_SETTLED)).extracting(data -> data.path("outcome").asText()).containsExactly("ok");
        var receipt = fixture.gateway.findReceiptByIdempotencyKey(fixture.gateway.lookups().get(0)).orElseThrow();
        assertThat(fixture.payloads(TOOL_RESULT)).extracting(data -> data.path("summaryText").asText())
                .anySatisfy(summary -> assertThat(summary).contains(receipt.receiptId(), receipt.status()));
        assertThat(fixture.payloads(UNCERTAIN_EFFECT_FENCE)).isEmpty();
    }

    @Test
    void stickilyDisablesOnlyWriteToolsAndNeverRecordsTheirIntent() {
        var fixture = new RuntimeFixture(false);
        fixture.enqueue("1", InboxManager.Kind.PROMPT, "查询并申请");
        fixture.model.then(calls(call("a", WRITE, "{}"), call("b", WRITE, "{\"days\":0}"),
                call("c", WRITE, DAYS), call("d", READ, "{\"unknown\":1}"),
                call("e", READ, "{\"unknown\":2}"), call("f", READ, "{}")));
        fixture.model.then(says("处理完成"));
        assertThat(fixture.run()).isEqualTo(StepOutcome.TURN_ENDED);
        assertThat(fixture.gateway.writes()).isEmpty();
        assertThat(fixture.gateway.reads()).hasSize(1);
        assertThat(fixture.payloads(EFFECT_INTENT)).isEmpty();
        assertThat(fixture.payloads(TOOL_ARGUMENT_RECOVERY)).extracting(data -> data.path("disabled").asBoolean())
                .containsExactly(false, true);
        assertThat(fixture.payloads(TOOL_RESULT).get(2).path("errorCode").asText()).isEqualTo("E_FORBIDDEN");
    }

    @Test
    void allowsOneT0RetryThenStopsAndDoesNotStreamRejectedText() {
        var fixture = new RuntimeFixture(false);
        fixture.enqueue("1", InboxManager.Kind.PROMPT, "查询");
        fixture.model.then(says("{\"name\":\"hr_leave_records\",\"arguments\":{}}"));
        fixture.model.then(request -> {
            assertThat(request.messages()).last().isInstanceOfSatisfying(ModelMessage.User.class,
                    user -> assertThat(user.text()).contains("tool_call_as_text"));
            return new ModelResponse(new ModelMessage.Assistant("被截断", List.of()), ModelResponse.FinishReason.LENGTH,
                    new ModelResponse.Usage(27, 6));
        });
        assertThat(fixture.run()).isEqualTo(StepOutcome.TURN_ENDED);
        assertThat(fixture.model.requests()).hasSize(2);
        assertThat(fixture.payloads(STEP_START)).extracting(node -> node.path("step").asInt()).containsExactly(1, 2);
        assertThat(fixture.payloads(STEP_END)).extracting(node -> node.path("step").asInt()).containsExactly(1, 2);
        assertThat(fixture.streamed).isEmpty();
        assertThat(fixture.payloads(ASSISTANT_MESSAGE).stream().filter(data -> data.has("correction"))).hasSize(1);
        var usage = fixture.runtime.snapshot().events().stream().map(row -> row.event())
                .filter(event -> COST_LEDGER.equals(event.type())).findFirst().orElseThrow();
        long requestSeq = usage.data().path("requestSeq").asLong();
        assertThat(usage.sourceEventSeqs()).containsExactly(requestSeq);
        assertThat(usage.register()).isNull();
        assertThat(usage.data().path("model").asText()).isEqualTo("model-v3");
        var trace = ConversationRuntimeTest.trace(fixture);
        assertThat(trace.entries().get((int) requestSeq - 1).request().usage().inputTokens()).isEqualTo(27);
        assertThat(trace.entries().get((int) usage.seq() - 1).context().step()).isEqualTo(2);
        fixture.enqueue("2", InboxManager.Kind.PROMPT, "重新查询");
        fixture.model.then(new ModelResponse(new ModelMessage.Assistant("又截断", List.of()), ModelResponse.FinishReason.LENGTH, null));
        fixture.model.then(says("完整答复"));
        assertThat(fixture.run()).isEqualTo(StepOutcome.TURN_ENDED);
        assertThat(fixture.streamed).containsExactly("完整答复");
        assertThat(fixture.payloads(ASSISTANT_MESSAGE).stream().filter(data -> data.has("correction"))
                .map(data -> data.path("correction").asText())).containsExactly("tool_call_as_text", "output_truncated");
    }

    @Test
    void correctionCannotExceedTheStepBudget() {
        var fixture = new RuntimeFixture(false);
        var original = fixture.revision(4);
        fixture.revisions.publish(new com.company.hrms.astra.core.AgentRevision(original.key(),
                new com.company.hrms.astra.core.AgentRevision.Model("budget", false, 1),
                original.persona(), original.catalog()));
        fixture.enqueue("1", InboxManager.Kind.PROMPT, "查询");
        fixture.model.then(new ModelResponse(new ModelMessage.Assistant("截断", List.of()),
                ModelResponse.FinishReason.LENGTH, null));
        assertThat(fixture.run()).isEqualTo(StepOutcome.TURN_ENDED);
        assertThat(fixture.model.requests()).hasSize(1);
        assertThat(fixture.payloads(TURN_END).get(0).path("reason").asText()).isEqualTo("step-budget");
    }

    @Test
    void addsRepeatRemindersAtThreeFiveAndEightIgnoringElapsedTime() {
        var fixture = new RuntimeFixture(false);
        fixture.enqueue("1", InboxManager.Kind.PROMPT, "反复查余额");
        for (int index = 1; index <= 8; index++) {
            fixture.model.then(calls(call("read" + index, READ, "{}")));
        }
        fixture.model.then(says("余额为十天"));
        assertThat(fixture.run()).isEqualTo(StepOutcome.TURN_ENDED);
        var results = fixture.payloads(TOOL_RESULT);
        assertThat(results.stream().filter(data -> data.path("summaryText").asText().contains("[Repeat reminder]"))
                .map(data -> data.path("toolUseId").asText())).containsExactly("read3", "read5", "read8");
    }
}
