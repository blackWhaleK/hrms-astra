package com.company.hrms.astra.testkit;

import com.company.hrms.astra.core.InboxManager;
import com.company.hrms.astra.core.SessionRuntime;
import com.company.hrms.astra.ledger.ContentBlob;
import com.company.hrms.astra.ledger.DecisionSnapshot;
import com.company.hrms.astra.ledger.Timeline;
import com.company.hrms.astra.ledger.TimelineProjector;
import com.company.hrms.astra.ledger.Trace;
import com.company.hrms.astra.ledger.TraceProjector;
import com.company.hrms.astra.protocol.OpState;
import com.company.hrms.astra.protocol.Sha256;
import com.company.hrms.astra.spi.loop.StepOutcome;
import com.company.hrms.astra.spi.model.ModelMessage;
import com.company.hrms.astra.spi.model.ModelProviderCatalog;
import com.company.hrms.astra.spi.model.ModelProviderCatalog.Provider;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;

import static com.company.hrms.astra.protocol.EventTypes.*;
import static com.company.hrms.astra.testkit.RuntimeFixture.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConversationRuntimeTest {
    @Test
    void readScopePayrollAndSteerSurviveColdRecoveryWithoutLeakingDetails() {
        var fixture = new RuntimeFixture(false);
        fixture.model.then(calls(call("denied", READ, "{\"target_rlzy_id\":\"OTHER\"}"),
                call("read", READ, "{}"), call("pay", PAY, "{}")));
        fixture.model.then(request -> {
            assertThat(request.messages()).last().isEqualTo(new ModelMessage.User("只查本月"));
            assertThat(request.messages().toString()).doesNotContain("51234");
            return says("已查询");
        });
        fixture.enqueue("1", InboxManager.Kind.PROMPT, "查询休假和工资");
        fixture.driver.advance();
        fixture.driver.advance();
        fixture.driver.advance();
        assertThat(fixture.runtime.opState().orElseThrow().phase().kind()).isEqualTo(OpState.PhaseKind.TOOLS);
        fixture.enqueue("2", InboxManager.Kind.STEER, "只查本月");
        assertThat(fixture.payloads(USER_MESSAGE)).hasSize(1);
        var monitor = fixture.runtime.schedulingMonitor();
        fixture.coldRestart();
        assertThat(fixture.runtime.schedulingMonitor()).isSameAs(monitor);
        assertThat(fixture.run()).isEqualTo(StepOutcome.TURN_ENDED);
        assertThat(fixture.gateway.reads()).hasSize(2);
        assertThat(fixture.payloads(TOOL_RESULT).get(0).path("errorCode").asText()).isEqualTo("E_DATA_SCOPE");
        assertThat(fixture.payloads(EFFECT_INTENT)).isEmpty();
        assertPayslip(fixture);
    }

    @Test
    void approvalResumesV3AfterV4PublicationThenNextTurnUsesV4() {
        var fixture = new RuntimeFixture(true);
        fixture.enqueue("1", InboxManager.Kind.PROMPT, "请假");
        fixture.model.then(calls(call("write", WRITE, "{\"days\":1}")));
        assertThat(fixture.run()).isEqualTo(StepOutcome.PARKED);
        var parkedTimeline = TimelineProjector.project(fixture.runtime.snapshot());
        assertThat(parkedTimeline.runState()).isEqualTo(Timeline.RunState.PARKED);
        assertThat(parkedTimeline.revisionChanges()).isEmpty();
        assertThat(fixture.gateway.writes()).isEmpty();
        assertThat(fixture.runtime.opState()).isEmpty();
        fixture.revisions.publish(fixture.revision(4));
        fixture.coldRestart();
        assertThat(fixture.run()).isEqualTo(StepOutcome.PARKED);
        var decision = fixture.runtime.snapshot().state().decisions().values().iterator().next();
        String id = decision.request().decisionId();
        assertThat(decision.request().argsPreview().path("days").asInt()).isEqualTo(1);
        assertThat(decision.request().requesterDeptName()).isEqualTo(EMPLOYEE.deptName());
        assertThatThrownBy(() -> fixture.runtime.answer(id, EMPLOYEE, true)).hasMessageContaining("无权");
        fixture.runtime.answer(id, APPROVER, true);
        fixture.model.then(says("写入完成"));
        assertThat(fixture.run()).isEqualTo(StepOutcome.TURN_ENDED);
        assertThat(fixture.gateway.writes()).hasSize(1);
        assertThat(TimelineProjector.project(fixture.runtime.snapshot()).revisionChanges()).isEmpty();
        fixture.enqueue("2", InboxManager.Kind.FOLLOW_UP, "再次查询");
        fixture.model.then(says("新版本"));
        assertThat(fixture.run()).isEqualTo(StepOutcome.TURN_ENDED);
        assertThat(fixture.model.requests()).extracting(request -> request.model())
                .containsExactly("model-v3", "model-v3", "model-v4");
        var pin = fixture.payloads(TURN_REVISION_PIN).get(1);
        assertThat(pin.path("fromRevision").asInt()).isEqualTo(3);
        assertThat(pin.path("toRevision").asInt()).isEqualTo(4);
        assertThat(trace(fixture).integrityStatus()).isEqualTo(Trace.IntegrityStatus.VERIFIED);

        fixture.revisions.activate(fixture.revision(3).key());
        fixture.enqueue("3", InboxManager.Kind.PROMPT, "回滚后查询");
        fixture.model.then(says("旧版本"));
        assertThat(fixture.run()).isEqualTo(StepOutcome.TURN_ENDED);
        var timeline = TimelineProjector.project(fixture.runtime.snapshot());
        assertThat(timeline.revisionChanges()).extracting(Timeline.RevisionChange::fromRevision).containsExactly(3, 4);
        assertThat(timeline.revisionChanges()).extracting(Timeline.RevisionChange::toRevision).containsExactly(4, 3);
    }

    private record Catalog(String defaultProvider, List<Provider> providers) implements ModelProviderCatalog {
    }

    private static RuntimeFixture withProviders() {
        var fixture = new RuntimeFixture(true);
        fixture.coldRestart(Clock.systemUTC(), new Catalog("deepseek", List.of(
                new Provider("deepseek", "外部", "original", true),
                new Provider("intranet", "内部", "internal", false))));
        return fixture;
    }

    @Test
    void disabledFollowUpFallsBackOnlyAfterPinnedApprovalResume() {
        var fixture = withProviders();
        fixture.enqueue("1", InboxManager.Kind.PROMPT, "请假");
        fixture.model.then(calls(call("write", WRITE, NODES.objectNode().put("days", 1).toString())));
        assertThat(fixture.run()).isEqualTo(StepOutcome.PARKED);
        fixture.runtime.enqueue(new InboxManager.Command("web", "2", InboxManager.Kind.FOLLOW_UP, "追问", "intranet"));
        fixture.coldRestart(Clock.systemUTC(), new Catalog("deepseek",
                List.of(new Provider("deepseek", "外部", "updated", false))));
        var decision = fixture.runtime.snapshot().state().decisions().values().iterator().next();
        fixture.runtime.answer(decision.request().decisionId(), APPROVER, true);
        fixture.model.then(says("已申请"));
        fixture.model.then(says("已处理"));
        assertThat(fixture.run()).isEqualTo(StepOutcome.TURN_ENDED);
        assertThat(fixture.run()).isEqualTo(StepOutcome.TURN_ENDED);
        assertThat(fixture.model.requests()).extracting(request -> request.model())
                .containsExactly("original", "original", "updated");
        assertThat(fixture.payloads(TURN_START)).extracting(data -> data.path("modelFallback").asBoolean())
                .containsExactly(false, false, true);
        assertThat(trace(fixture).entries()).extracting(entry -> entry.context().modelSelection())
                .contains(new Trace.ModelSelection("intranet", "deepseek", "updated", true, null, null));
        assertThat(TimelineProjector.project(fixture.runtime.snapshot()).entries())
                .anyMatch(entry -> entry instanceof Timeline.ModelNotice notice && notice.text().contains("deepseek"));
    }

    @Test
    void missingDefaultRejectsOnlyUnavailableInputsWithoutAddingThemToContext() {
        var fixture = withProviders();
        var kind = InboxManager.Kind.FOLLOW_UP;
        fixture.runtime.enqueue(new InboxManager.Command("web", "1", kind, "不可执行", "intranet"));
        fixture.enqueue("2", kind, "默认不可用");
        fixture.runtime.enqueue(new InboxManager.Command("web", "3", kind, "继续", "deepseek"));
        fixture.coldRestart(Clock.systemUTC(), new Catalog("missing",
                List.of(new Provider("deepseek", "外部", "enabled", true))));
        fixture.model.then(says("完成"));
        assertThat(fixture.run()).isEqualTo(StepOutcome.TURN_ENDED);
        assertThat(fixture.run()).isEqualTo(StepOutcome.IDLE);
        assertThat(fixture.payloads(USER_MESSAGE)).extracting(data -> data.path("text").asText()).containsExactly("继续");
        assertThat(fixture.payloads(INBOX)).filteredOn(data -> data.path("rejected").asBoolean())
                .hasSize(2).allSatisfy(data -> assertThat(data.path("pending").booleanValue()).isFalse());
        assertThat(trace(fixture).entries()).extracting(entry -> entry.context().modelSelection())
                .contains(new Trace.ModelSelection("intranet", null, null, false, "E_SEAM_MISSING", "1"));
    }

    @Test
    void anAnswerAtExpiryPersistsExpirationAndCannotExecuteTheWrite() {
        var fixture = new RuntimeFixture(true);
        fixture.enqueue("1", InboxManager.Kind.PROMPT, "请假");
        fixture.model.then(calls(call("write", WRITE, NODES.objectNode().put("days", 1).toString())));
        assertThat(fixture.run()).isEqualTo(StepOutcome.PARKED);
        var pending = fixture.runtime.snapshot().state().decisions().values().iterator().next();

        fixture.coldRestart(Clock.fixed(pending.request().expiresAt(), ZoneOffset.UTC));
        var answer = new SessionRuntime.ApprovalAnswer(pending.request().decisionId(), APPROVER, true, pending.revision(), null);
        var expired = fixture.runtime.answer(answer);
        assertThat(expired.status()).isEqualTo(DecisionSnapshot.Status.EXPIRED);
        assertThat(expired.revision()).isEqualTo(2);
        assertThatThrownBy(() -> fixture.runtime.answer(answer)).hasMessageContaining("已变化");

        fixture.model.then(says("该申请已过期"));
        assertThat(fixture.run()).isEqualTo(StepOutcome.TURN_ENDED);
        assertThat(fixture.gateway.writes()).isEmpty();
        assertThat(fixture.payloads(EFFECT_INTENT)).isEmpty();
    }

    @Test
    void cancellationClosesUnexecutedToolAndLeavesRecoverableHistory() {
        var fixture = new RuntimeFixture(false);
        fixture.enqueue("1", InboxManager.Kind.PROMPT, "请假");
        fixture.model.then(calls(call("write", WRITE, "{\"days\":1}")));
        fixture.driver.advance();
        fixture.driver.advance();
        fixture.driver.advance();
        assertThat(fixture.runtime.cancel()).isTrue();
        fixture.coldRestart();
        assertThat(fixture.run()).isEqualTo(StepOutcome.TURN_ENDED);
        assertThat(fixture.gateway.writes()).isEmpty();
        assertThat(fixture.payloads(TURN_END).get(0).path("reason").asText()).isEqualTo("cancelled");
        assertThat(fixture.payloads(TOOL_RESULT).get(0).path("skipped").asBoolean()).isTrue();
    }

    private static void assertPayslip(RuntimeFixture fixture) {
        var row = fixture.runtime.snapshot().events().stream().filter(event -> event.hasEncryptedDetails())
                .findFirst().orElseThrow();
        assertThat(row.event().uiDetails()).isNull();
        assertThat(new String(fixture.cipher.decrypt(row.detailsEnc(),
                SessionRuntime.detailsAad("session", row.event().seq())), UTF_8)).contains("51234");
        assertThatThrownBy(() -> fixture.cipher.decrypt(row.detailsEnc(),
                SessionRuntime.detailsAad("session", row.event().seq() + 1))).hasMessageContaining("认证失败");
        var timeline = TimelineProjector.project(fixture.runtime.snapshot());
        assertThat(timeline.entries()).anyMatch(entry -> entry instanceof Timeline.SecureCard);
        assertThat(timeline.toString()).doesNotContain("51234");
        var trace = trace(fixture);
        assertThat(trace.entries()).anyMatch(entry -> entry.event().seq() == row.event().seq()
                && "pay".equals(entry.context().toolUseId()));
        assertThat(trace.toString()).doesNotContain("51234");
    }

    static Trace trace(RuntimeFixture fixture) {
        var contents = new HashMap<String, ContentBlob>();
        for (var header : fixture.payloads(REQUEST_HEADER)) {
            for (String key : new String[]{"promptSectionsBlobHash", "toolSchemasBlobHash"}) {
                String digest = header.path(key).asText();
                assertThat(Sha256.isValidHex(digest)).isTrue();
                contents.put(digest, fixture.blobs.find(digest).orElseThrow());
            }
        }
        return TraceProjector.project(fixture.runtime.snapshot(), contents);
    }
}
