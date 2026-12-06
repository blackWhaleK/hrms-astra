package com.company.hrms.astra.ledger;

import com.company.hrms.astra.protocol.Event;
import com.company.hrms.astra.protocol.Sha256;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.company.hrms.astra.ledger.DecisionReducerTest.decision;
import static com.company.hrms.astra.ledger.EventStoreTest.*;
import static com.company.hrms.astra.ledger.LedgerTestEvents.*;
import static com.company.hrms.astra.protocol.EventTypes.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

class ProjectionTest {

    @Test
    void timelineShowsMessagesToolProgressAndLatestApprovalWithoutArguments() {
        var store = new InMemoryEventStore();
        var snapshot = store.append(batch(0, pending(start()), pending(turn()), pending(step()), pending(call(4)),
                pending(decision(5, 1, "PENDING")), pending(decision(6, 2, "APPROVED")),
                pending(decision(7, 3, "CONSUMED")),
                pending(event(8, TOOL_RESULT, json().put("toolUseId", "call_1").put("summaryText", "已完成"))),
                pending(event(9, ASSISTANT_MESSAGE, json().put("text", "申请已提交"))),
                pending(event(10, STEP_END, json().put("step", 1))),
                pending(event(11, TURN_END, json().put("turn", 1))),
                pending(event(12, USER_MESSAGE, json().put("text", "谢谢")))));

        Timeline timeline = TimelineProjector.project(snapshot);

        assertThat(timeline.headSeq()).isEqualTo(12);
        assertThat(timeline.runState()).isEqualTo(Timeline.RunState.IDLE);
        assertThat(timeline.entries()).hasSize(5);
        assertThat(timeline.entries().get(0)).isInstanceOfSatisfying(Timeline.ToolProgress.class,
                progress -> assertThat(progress.status()).isEqualTo(Timeline.ToolStatus.STARTED));
        assertThat(timeline.entries().get(1)).isInstanceOfSatisfying(Timeline.ApprovalCard.class, card -> {
            assertThat(card.position().seq()).isEqualTo(5);
            assertThat(card.status()).isEqualTo(DecisionSnapshot.Status.CONSUMED);
            assertThat(card.revision()).isEqualTo(3);
        });
        assertThat(timeline.entries().get(2)).isInstanceOfSatisfying(Timeline.ToolProgress.class, progress -> {
            assertThat(progress.toolName()).isEqualTo("hr_leave_apply");
            assertThat(progress.summaryText()).isEqualTo("已完成");
        });
        assertThat(timeline.toString()).doesNotContain("argsPreview", "days");
        var projected = TraceProjector.project(snapshot, Map.of());
        assertThat(projected.entries().get(4).context().decisionStatus()).isEqualTo(DecisionSnapshot.Status.PENDING);
        assertThat(projected.entries().get(7).context().toolName()).isEqualTo("hr_leave_apply");
        assertThat(projected.toString()).doesNotContain("argsPreview", "days");
    }

    @Test
    void projectsOnlyStructuredPolicyCitationsFromCompleteHistory() {
        String opening = "<untrusted_tool_data tool=\"hr_policy_search\">\n";
        String closing = "\n</untrusted_tool_data>";
        String result = """
                [{"title":"假期制度","section_path":"假期 / 年假","version":"2","content":"&lt;示例&gt; &amp;lt;"},
                 {"title":"缺少版本","content":"其他数据"}]
                """;
        assertThat(PolicyCitations.project("hr_policy_search", opening + result + closing))
                .containsExactly(new Timeline.PolicyCitation("假期制度", "假期 / 年假", "2", "<示例> &lt;"));
        assertThat(PolicyCitations.project("hr_policy_search", opening + "[{…[truncated]" + closing)).isEmpty();
        assertThat(PolicyCitations.project("hr_other", opening + result + closing)).isEmpty();
    }

    @Test
    void l4ResultProducesOnlySafeProgressAndCard() {
        var base = event(5, TOOL_RESULT, json().put("toolUseId", "call_1").put("summaryText", "51234"));
        var secured = new Event(KEY, 5, TOOL_RESULT, base.lane(), base.origin(), base.trust(), null, null,
                base.sourceEventSeqs(), false, base.data(), json().put("amount", 51234), ACTOR, base.at());
        var snapshot = new InMemoryEventStore().append(batch(0, pending(start()), pending(turn()), pending(step()),
                pending(call(4)), new EventStore.PendingEvent(secured, new byte[]{1, 2, 3}),
                pending(event(6, STEP_END, json().put("step", 1))),
                pending(event(7, TURN_END, json().put("turn", 1)))));

        Timeline timeline = TimelineProjector.project(snapshot);
        Trace trace = TraceProjector.project(snapshot, Map.of());

        assertThat(timeline.entries().get(1)).isInstanceOfSatisfying(Timeline.ToolProgress.class,
                progress -> assertThat(progress.summaryText()).isNull());
        assertThat(timeline.entries().get(2)).isInstanceOfSatisfying(Timeline.SecureCard.class,
                secureCard -> assertThat(secureCard.position().seq()).isEqualTo(5));
        assertThat(timeline.toString()).doesNotContain("51234", "detailsEnc", "uiDetails");
        assertThat(trace.entries().get(4).context().toolUseId())
                .isEqualTo(trace.entries().get(3).context().toolUseId()).isEqualTo("call_1");
        assertThat(trace.entries().get(4).message().text()).contains("受保护");
        assertThat(trace.toString()).doesNotContain("51234", "detailsEnc");
    }

    @Test
    void traceProjectsOnlySafeMessageFieldsAndChecksUsageReference() {
        var assistant = json().put("text", "联系电话 13600009999");
        assistant.putArray("toolCalls").addObject().put("toolUseId", "call_1")
                .put("toolName", "hr_leave_apply").put("rawArguments", "PRIVATE_TOOL_INPUT");
        var valid = usage(5, 4, 4);
        var mismatched = usage(8, 7, 4);
        var store = new InMemoryEventStore();
        var snapshot = store.append(batch(0, pending(start()), pending(turn()), pending(step()),
                pending(event(4, REQUEST_HEADER, json().put("agentRevision", 3).put("model", "fixture"))),
                pending(valid), pending(event(6, ASSISTANT_MESSAGE, assistant)),
                pending(event(7, REQUEST_HEADER, json().put("agentRevision", 3))), pending(mismatched),
                pending(event(9, STEP_END, json().put("step", 1))),
                pending(event(10, TURN_END, json().put("turn", 1)))));

        var entries = TraceProjector.project(snapshot, Map.of()).entries();
        assertThat(entries.get(3).request().model()).isEqualTo("fixture");
        assertThat(entries.get(3).request().usage()).isEqualTo(new Trace.Usage(12, 0, 5));
        assertThat(entries.get(4).event().sourceEventSeqs()).containsExactly(4L);
        assertThat(entries.get(5).message().text()).isEqualTo("联系电话 ****");
        assertThat(entries.get(5).message().tools()).containsExactly(new Trace.ToolReference("call_1", "hr_leave_apply"));
        assertThat(entries.get(6).request().usage()).isNull();
        assertThat(entries.toString()).doesNotContain("PRIVATE_TOOL_INPUT", "13600009999");
    }

    private static Event usage(long seq, long requestSeq, long sourceSeq) {
        Event base = event(seq, COST_LEDGER, json().put("requestSeq", requestSeq)
                .put("model", "fixture").put("inputTokens", 12).put("outputTokens", 0));
        return new Event(KEY, seq, COST_LEDGER, base.lane(), base.origin(), base.trust(), null, null,
                List.of(sourceSeq), false, base.data(), null, ACTOR, base.at());
    }

    @Test
    void traceProjectsLockedVersionAndVerifiedContentAddressedPromptParts() {
        var prompts = promptBlob();
        var schemas = schemaBlob();
        var snapshot = traceLedger(prompts, schemas);
        var blobs = Map.of(prompts.sha256(), prompts, schemas.sha256(), schemas);

        Trace trace = TraceProjector.project(snapshot, blobs);
        var request = trace.entries().get(3).request();

        assertThat(trace.integrityStatus()).isEqualTo(Trace.IntegrityStatus.VERIFIED);
        assertThat(trace.head()).isEqualTo(snapshot.head());
        assertThat(trace.entries().get(3).context().agentRevision()).isEqualTo(3);
        assertThat(request.agentRevision()).isEqualTo(3);
        assertThat(request.hashes().toolSchemaHash()).isEqualTo(digest("模型工具"));
        assertThat(request.promptSections()).extracting(Trace.PromptPart::source).containsExactly("plugin", "skill");
        assertThat(request.promptSections()).extracting(Trace.PromptPart::revision).containsExactly("1", "2");
        assertThat(request.promptSections()).extracting(Trace.PromptPart::text).containsExactly("片段", "技能");
        assertThat(request.disclosedTools()).containsExactly("hr_leave_records");
        assertThat(request.loadedSkills()).containsExactly(new Trace.LoadedSkill("leave", "2"));
        assertThat(request.toolSchemas()).extracting(Trace.ToolSchemaView::name).containsExactly("hr_leave_records");
        assertThat(TraceProjector.project(snapshot, Map.of()).entries().get(3).request().promptSections())
                .extracting(Trace.PromptPart::source).containsExactly("plugin");
    }

    @Test
    void traceReportsFaultWithoutProjectingTamperedEventsOrContent() {
        var expectedPrompt = promptBlob();
        var snapshot = traceLedger(expectedPrompt, schemaBlob());
        var wrongContent = new ContentBlob(ContentBlob.Kind.PROMPT_SECTIONS, JsonNodeFactory.instance.arrayNode());
        Trace wrongBlob = TraceProjector.project(snapshot, Map.of(expectedPrompt.sha256(), wrongContent));
        assertThat(wrongBlob.integrityStatus()).isEqualTo(Trace.IntegrityStatus.FAILED);
        assertThat(wrongBlob.faultSeq()).isEqualTo(4);
        assertThat(wrongBlob.entries()).isEmpty();

        var tampered = new ArrayList<>(snapshot.events());
        tampered.set(3, new StoredEvent(event(4, REQUEST_HEADER, json().put("agentRevision", 5)),
                null, tampered.get(3).integrity()));
        var damaged = new LedgerSnapshot(snapshot.state(), snapshot.head(), tampered);
        Trace wrongChain = TraceProjector.project(damaged, Map.of());
        assertThat(wrongChain.integrityStatus()).isEqualTo(Trace.IntegrityStatus.FAILED);
        assertThat(wrongChain.faultSeq()).isEqualTo(4);
        LedgerIntegrityVerifierTest.assertIntegrity(() -> TimelineProjector.project(damaged), 4);
    }

    private static LedgerSnapshot traceLedger(ContentBlob prompts, ContentBlob schemas) {
        var header = json().put("agentId", "hr-self-service").put("agentRevision", 3)
                .put("promptPrefixHash", digest("前缀")).put("fullPromptHash", digest("全文"))
                .put("toolSchemaHash", digest("模型工具")).put("promptSectionsBlobHash", prompts.sha256())
                .put("toolSchemasBlobHash", schemas.sha256());
        header.putArray("disclosedTools").add("hr_leave_records");
        header.putArray("loadedSkills").addObject().put("skillId", "leave").put("revisionNo", 2);
        header.putArray("promptSections").addObject().put("source", "plugin").put("revision", "1")
                .put("name", "bundle.skills").put("sha256", digest("片段"));
        return new InMemoryEventStore().append(batch(0, pending(start()), pending(turn()), pending(step()),
                pending(event(4, REQUEST_HEADER, header)), pending(event(5, STEP_END, json().put("step", 1))),
                pending(event(6, TURN_END, json().put("turn", 1)))));
    }

    private static ContentBlob promptBlob() {
        var nodes = JsonNodeFactory.instance.arrayNode();
        nodes.addObject().put("name", "bundle.skills").put("source", "plugin").put("revision", 1)
                .put("sha256", digest("片段")).put("text", "片段");
        nodes.addObject().put("name", "bundle.skills").put("source", "skill").put("revision", 2)
                .put("sha256", digest("技能")).put("text", "技能");
        return new ContentBlob(ContentBlob.Kind.PROMPT_SECTIONS, nodes);
    }

    private static ContentBlob schemaBlob() {
        var nodes = JsonNodeFactory.instance.arrayNode();
        nodes.addObject().put("name", "hr_leave_records").put("description", "查询休假")
                .putObject("inputSchema").put("type", "object");
        return new ContentBlob(ContentBlob.Kind.TOOL_SCHEMAS, nodes);
    }

    private static String digest(String value) {
        return Sha256.hex(value.getBytes(UTF_8));
    }
}
