package com.company.hrms.astra.testkit;

import com.company.hrms.astra.core.AgentRevision;
import com.company.hrms.astra.core.InboxManager;
import com.company.hrms.astra.spi.hrms.HrmsGateway;
import com.company.hrms.astra.spi.loop.StepOutcome;
import com.company.hrms.astra.spi.model.ModelAdapter;
import com.company.hrms.astra.spi.model.ModelMessage;
import com.company.hrms.astra.spi.model.ModelProviderCatalog;
import com.company.hrms.astra.spi.model.ModelRequest;
import com.company.hrms.astra.spi.model.ModelResponse;
import com.company.hrms.astra.spi.prompt.PromptSection;
import com.company.hrms.astra.spi.skill.ActivationMode;
import com.company.hrms.astra.spi.skill.SkillDef;
import com.company.hrms.astra.spi.tool.DeferLoading;
import com.company.hrms.astra.spi.tool.Sensitivity;
import com.company.hrms.astra.spi.tool.ToolSchema;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import static com.company.hrms.astra.protocol.EventTypes.COMPACTION_SUMMARY;
import static com.company.hrms.astra.protocol.EventTypes.REQUEST_HEADER;
import static com.company.hrms.astra.protocol.EventTypes.TOOL_RESULT;
import static com.company.hrms.astra.testkit.ConversationRuntimeTest.trace;
import static com.company.hrms.astra.testkit.RuntimeFixture.*;
import static org.assertj.core.api.Assertions.assertThat;

class DisclosureRuntimeTest {
    @Test
    void exposesDeferredSchemasAndOnDemandSkillOnlyAfterApprovedBuiltinCalls() {
        var fixture = new RuntimeFixture(false);
        var tools = IntStream.range(0, 16).mapToObj(index -> fixture.read("read_" + index,
                HrmsGateway.ReadOperation.LEAVE_RECORDS, Sensitivity.L1, DeferLoading.AUTO)).toList();
        var always = new AgentRevision.Skill(new SkillDef("always", "基本", "通用", "通用正文", ActivationMode.ALWAYS), 1);
        var lazy = new AgentRevision.Skill(new SkillDef("leave", "休假", "休假", "按需正文", ActivationMode.ON_DEMAND), 2);
        fixture.revisions.publish(revision(4, new AgentRevision.Catalog(tools, List.of(), List.of(always, lazy))));
        fixture.enqueue("1", InboxManager.Kind.PROMPT, "查询休假");
        fixture.model.then(request -> {
            assertThat(request.tools()).extracting(ToolSchema::name).containsExactly("tool_describe", "skill_load");
            assertThat(request.promptSections()).extracting(PromptSection::text).doesNotContain("按需正文");
            return calls(call("hidden", "read_1", "{}"), call("tool", "tool_describe", "{\"name\":\"read_1\"}"),
                    call("skill", "skill_load", "{\"skillId\":\"leave\"}"));
        });
        fixture.model.then(request -> {
            assertThat(request.tools()).extracting(ToolSchema::name).contains("read_1").doesNotContain("read_2", "skill_load");
            assertThat(request.promptSections()).extracting(PromptSection::text).contains("通用正文", "按需正文");
            return calls(call("query", "read_1", "{}"));
        });
        fixture.model.then(says("已查到记录"));
        assertThat(fixture.run()).isEqualTo(StepOutcome.TURN_ENDED);
        assertThat(fixture.gateway.reads()).hasSize(1);
        assertThat(fixture.payloads(TOOL_RESULT).get(0).path("errorCode").asText()).isEqualTo("E_FORBIDDEN");
        assertThat(trace(fixture).entries()).anyMatch(entry -> entry.request() != null
                && entry.request().loadedSkills().stream().anyMatch(skill -> skill.skillId().equals("leave")));
    }

    @Test
    void explicitProviderSurvivesCompactionAndSteeringAcrossChangedCatalogs() {
        var fixture = new RuntimeFixture(false);
        fixture.coldRestart(Clock.systemUTC(), new Catalog(fixture.model, "locked", true));
        fixture.runtime.enqueue(new InboxManager.Command("web", "1", InboxManager.Kind.PROMPT, "查询", "intranet"));
        fixture.driver.advance();
        assertThat(fixture.runtime.requestCompaction()).isTrue();
        fixture.coldRestart(Clock.systemUTC(), new Catalog(fixture.model, "changed", false));
        fixture.runtime.enqueue(new InboxManager.Command("web", "2", InboxManager.Kind.STEER, "只看本月", "deepseek"));
        fixture.model.then(says("先前查询"));
        fixture.model.then(says("已处理"));
        assertThat(fixture.run()).isEqualTo(StepOutcome.TURN_ENDED);
        assertThat(fixture.model.requests()).hasSize(2).allSatisfy(request -> {
            assertThat(request.rlzyId()).isEqualTo(EMPLOYEE.rlzyId());
            assertThat(request.modelProvider()).isEqualTo("intranet");
            assertThat(request.model()).isEqualTo("locked");
            assertThat(request.streamingEnabled()).isTrue();
        });
        assertThat(fixture.model.requests().get(1).messages()).last().isEqualTo(new ModelMessage.User("只看本月"));
        fixture.enqueue("3", InboxManager.Kind.FOLLOW_UP, "下一问");
        fixture.model.then(says("新回合"));
        assertThat(fixture.run()).isEqualTo(StepOutcome.TURN_ENDED);
        assertThat(fixture.model.requests().get(2).modelProvider()).isEqualTo("deepseek");
        assertThat(fixture.model.requests().get(2).streamingEnabled()).isFalse();
    }

    private record Catalog(ModelAdapter delegate, String model, boolean streaming) implements ModelAdapter, ModelProviderCatalog {
        @Override public String defaultProvider() { return "deepseek"; }

        @Override public List<Provider> providers() {
            return List.of(new Provider("deepseek", "外部", "external", false),
                    new Provider("intranet", "内部", model, streaming));
        }

        @Override public ModelResponse respond(ModelRequest request, Consumer<String> onTextDelta) {
            return delegate.respond(request, onTextDelta);
        }
    }

    @Test
    void compactsAtCheckpointThenContinuesFromTheLedgerSummary() {
        var fixture = new RuntimeFixture(false);
        fixture.enqueue("1", InboxManager.Kind.PROMPT, "查询休假");
        fixture.driver.advance();
        assertThat(fixture.runtime.requestCompaction()).isTrue();
        fixture.coldRestart();
        fixture.model.then(request -> {
            assertThat(request.tools()).isEmpty();
            var summary = says("员工需要查询休假");
            return new ModelResponse(summary.message(), summary.finishReason(), new ModelResponse.Usage(41, 3));
        });
        fixture.model.then(request -> {
            assertThat(request.messages()).containsExactly(new ModelMessage.User("先前对话摘要：员工需要查询休假"));
            return says("已处理");
        });
        assertThat(fixture.run()).isEqualTo(StepOutcome.TURN_ENDED);
        assertThat(fixture.payloads(COMPACTION_SUMMARY)).hasSize(1);
        var entries = trace(fixture).entries();
        var requests = entries.stream().filter(entry -> REQUEST_HEADER.equals(entry.event().type())).toList();
        var summary = entries.stream().filter(entry -> COMPACTION_SUMMARY.equals(entry.event().type())).findFirst().orElseThrow();
        assertThat(requests.get(0).request().messages().compaction()).isTrue();
        assertThat(requests.get(0).request().usage().inputTokens()).isEqualTo(41);
        assertThat(requests.get(1).request().messages().fromSeq()).isEqualTo(summary.event().seq());
        assertThat(requests.get(1).request().usage()).isNull();
        assertThat(summary.message().text()).isEqualTo("先前对话摘要：员工需要查询休假");
    }
}
