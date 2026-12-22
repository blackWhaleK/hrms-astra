package com.company.hrms.astra.testkit;

import com.company.hrms.astra.core.AgentRevision;
import com.company.hrms.astra.core.InboxManager;
import com.company.hrms.astra.ledger.DecisionSnapshot;
import com.company.hrms.astra.ledger.Timeline;
import com.company.hrms.astra.ledger.TimelineProjector;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.protocol.Trust;
import com.company.hrms.astra.spi.loop.StepOutcome;
import com.company.hrms.astra.spi.tool.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static com.company.hrms.astra.protocol.EventTypes.*;
import static com.company.hrms.astra.testkit.RuntimeFixture.*;
import static org.assertj.core.api.Assertions.*;

class WorkspaceRuntimeTest {
    private static final String ASK = "ask_user_question";
    private static final String QUESTIONS = """
            {"questions":[{"id":"a","question":"选一个","options":["甲","乙"]}]}
            """;

    @Test
    void localCrashReusesEffectIdAndFailuresNeverCreateReconciliation() {
        var keys = new ArrayList<String>();
        var writer = tool("file_write", ToolMeta.EffectKind.LOCAL, invocation -> {
            keys.add(invocation.effectId());
            if (keys.size() == 1) {
                throw new AssertionError("模拟落盘后宕机");
            }
            if (keys.size() == 3) {
                throw new AstraException(ErrorCode.E_QUOTA, "私密正文");
            }
            return new ToolResult("已写", Trust.UNTRUSTED, null);
        });
        var fixture = start(writer);
        fixture.model.then(calls(call("a", "file_write", "{}"), call("b", "file_write", "{}")));
        fixture.model.then(says("完成"));
        assertThatThrownBy(fixture::run).isInstanceOf(AssertionError.class).hasMessageContaining("宕机");
        fixture.coldRestart();
        assertThat(fixture.run()).isEqualTo(StepOutcome.TURN_ENDED);
        assertThat(keys).hasSize(3);
        assertThat(keys.get(0)).isNotBlank().isEqualTo(keys.get(1)).isNotEqualTo(keys.get(2));
        assertThat(fixture.gateway.lookups()).isEmpty();
        assertThat(fixture.payloads(EFFECT_INTENT)).hasSize(2).allSatisfy(event -> {
            assertThat(event.path("effectKind").asText()).isEqualTo("LOCAL");
            assertThat(event.has("groupId")).isFalse();
        });
        assertThat(fixture.payloads(EFFECT_SETTLED)).extracting(e -> e.path("outcome").asText()).containsExactly("ok","failed");
        assertThat(fixture.payloads(TOOL_RESULT).get(1).toString()).contains("E_QUOTA").doesNotContain("私密正文");
        assertThat(fixture.payloads(UNCERTAIN_EFFECT_FENCE)).isEmpty();
        assertThat(fixture.payloads(DECISION_STATE)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void onlyOwnerAnswersOrSkipsAndResumesPinnedTurn(boolean skip) {
        var fixture = start(tool(ASK, ToolMeta.EffectKind.INTERACTIVE, i -> { throw new AssertionError(); }));
        fixture.model.then(calls(call("ask", ASK, QUESTIONS)));
        fixture.model.then(says("继续"));
        assertThat(fixture.run()).isEqualTo(StepOutcome.PARKED);
        assertThat(TimelineProjector.project(fixture.runtime.snapshot()).entries())
                .noneMatch(Timeline.ApprovalCard.class::isInstance)
                .anyMatch(e -> e instanceof Timeline.QuestionCard q && q.questions().size() == 1);
        var pending = fixture.payloads(DECISION_STATE).get(0);
        String id = pending.get("decisionId").asText();
        assertThat(pending.get("groupId").asText()).isEqualTo("self:owner");
        assertThat(pending.get("eligible_rlzy_ids")).containsExactly(NODES.textNode(EMPLOYEE.rlzyId()));
        assertThat(pending.get("forbidSelfApproval").asBoolean()).isFalse();
        fixture.revisions.publish(fixture.revision(5));
        fixture.coldRestart();
        assertThat(fixture.run()).isEqualTo(StepOutcome.PARKED);
        assertThatThrownBy(() -> fixture.runtime.answer(id, EMPLOYEE, true)).isInstanceOf(AstraException.class);
        assertThatThrownBy(() -> fixture.runtime.answerQuestion(id, APPROVER, 1, null))
                .isInstanceOfSatisfying(AstraException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.E_FORBIDDEN));
        var answer = NODES.objectNode();
        var choices = answer.putArray("answers").addObject().put("id", "a").putArray("selected").add("丙");
        assertThatThrownBy(() -> fixture.runtime.answerQuestion(id, EMPLOYEE, 1, answer)).isInstanceOf(AstraException.class);
        choices.removeAll().add("乙");
        fixture.runtime.answerQuestion(id, EMPLOYEE, 1, skip ? null : answer);
        assertThatThrownBy(() -> fixture.runtime.answerQuestion(id, EMPLOYEE, 1, null)).isInstanceOf(AstraException.class);
        fixture.coldRestart();
        assertThat(fixture.run()).isEqualTo(StepOutcome.TURN_ENDED);
        var snapshot = fixture.runtime.snapshot();
        assertThat(snapshot.state().decisions().get(id).status()).isEqualTo(skip
                ? DecisionSnapshot.Status.REJECTED : DecisionSnapshot.Status.CONSUMED);
        assertThat(snapshot.events()).filteredOn(row -> row.event().type().equals(TOOL_RESULT)).singleElement()
                .satisfies(row -> {
                    assertThat(row.event().trust()).isEqualTo(Trust.UNTRUSTED);
                    assertThat(row.event().data().path("summaryText").asText()).contains(skip ? "跳过" : "乙");
                });
        assertThat(fixture.payloads(EFFECT_INTENT)).isEmpty();
        assertThat(fixture.payloads(REQUEST_HEADER)).allMatch(e -> e.path("agentRevision").asInt() == 4);
    }

    @Test
    void projectsOnlyLatestPlanAndKeepsStaticPrefixAcrossChanges() {
        ToolHandler echo = i -> new ToolResult(i.arguments().toString(), Trust.UNTRUSTED, null);
        var fixture = start(tool("todo_write", ToolMeta.EffectKind.NONE, echo),
                tool("file_present", ToolMeta.EffectKind.NONE, echo), tool("ui_render", ToolMeta.EffectKind.NONE, echo));
        String plan = """
                {"todos":[{"id":"1","title":"检查<文件>","status":"pending"}]}
                """;
        fixture.model.then(calls(call("1","todo_write", plan)));
        fixture.model.then(calls(call("2","todo_write", plan.replace("pending", "completed")),
                call("3","file_present", """
                        {"kind":"deliverable","path":"outputs/a.txt","fileName":"a.txt"}
                        """), call("4","ui_render", """
                        {"viewType":"table","title":"摘要","spec":{"rows":[]}}
                        """)));
        fixture.model.then(says("完成"));
        assertThat(fixture.run()).isEqualTo(StepOutcome.TURN_ENDED);
        var entries = TimelineProjector.project(fixture.runtime.snapshot()).entries();
        assertThat(entries).filteredOn(Timeline.TodoPlan.class::isInstance).singleElement().asString().contains("completed");
        assertThat(entries).anyMatch(Timeline.FileArtifact.class::isInstance).anyMatch(Timeline.UiView.class::isInstance)
                .noneMatch(Timeline.SecureCard.class::isInstance);
        assertThat(fixture.model.requests().get(1).promptSections().toString()).contains("检查&lt;文件&gt;");
        assertThat(fixture.model.requests().get(2).promptSections().toString()).doesNotContain("检查");
        assertThat(fixture.payloads(REQUEST_HEADER)).extracting(h -> h.path("promptPrefixHash").asText())
                .hasSize(3).containsOnly(fixture.payloads(REQUEST_HEADER).get(0).path("promptPrefixHash").asText());
    }

    private static RuntimeFixture start(AgentRevision.Tool... tools) {
        var fixture = new RuntimeFixture(true);
        fixture.revisions.publish(revision(4, new AgentRevision.Catalog(List.of(tools), List.of(), List.of())));
        fixture.enqueue("1", InboxManager.Kind.PROMPT, "开始");
        return fixture;
    }

    private static AgentRevision.Tool tool(String name, ToolMeta.EffectKind kind, ToolHandler handler) {
        boolean local = kind == ToolMeta.EffectKind.LOCAL;
        var meta = new ToolMeta(!local, false, false, local ? ReplayPolicy.IDEMPOTENT : ReplayPolicy.SAFE,
                Sensitivity.L2, Set.of(), Set.of(), DeferLoading.AUTO, 2, kind);
        return new AgentRevision.Tool(new ToolDef(new ToolSchema(name, name, NODES.objectNode()), meta, handler), null);
    }
}
