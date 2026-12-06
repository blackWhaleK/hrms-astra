package com.company.hrms.astra.core;

import com.company.hrms.astra.protocol.Trust;
import com.company.hrms.astra.spi.model.ModelToolCall;
import com.company.hrms.astra.spi.prompt.PromptSection;
import com.company.hrms.astra.spi.skill.ActivationMode;
import com.company.hrms.astra.spi.skill.SkillDef;
import com.company.hrms.astra.spi.tool.*;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class PromptComposerTest {
    @Test
    void defersAutoToolsOverThresholdAndKeepsOnDemandSkillBodiesPrivateUntilLoaded() {
        var journal = RevisionPinResolverTest.journal();
        var tools = IntStream.range(0, 16).mapToObj(index -> tool("tool_" + index)).toList();
        var skill = new AgentRevision.Skill(new SkillDef("leave", "休假", "规则", "专项规则正文", ActivationMode.ON_DEMAND), 3);
        var revision = new AgentRevision(new AgentRevision.Key("hr", 3), new AgentRevision.Model("model", false, 8),
                "助手", new AgentRevision.Catalog(tools, List.of(), List.of(skill)));
        var plan = new PromptComposer(Clock.systemUTC()).compose(revision, journal.identity().actor(), journal.load(), List.of());
        assertThat(plan.deferredTools()).hasSize(16);
        assertThat(plan.request().tools()).extracting(ToolSchema::name)
                .containsExactly("tool_describe", "skill_load");
        assertThat(plan.request().promptSections()).extracting(PromptSection::text)
                .noneMatch(text -> text.contains("专项规则正文"));
        var disclosed = Disclosure.execute(new ModelToolCall("a", "tool_describe", "{\"name\":\"tool_0\"}"), plan);
        assertThat(disclosed.value()).isEqualTo("tool_0");
    }

    private static AgentRevision.Tool tool(String name) {
        var definition = new ToolDef(new ToolSchema(name, "查询", CoreJson.object()),
                new ToolMeta(true, false, false, ReplayPolicy.SAFE, Sensitivity.L1, Set.of(), Set.of(),
                        DeferLoading.AUTO, 2), call -> new ToolResult("结果", Trust.TRUSTED, null));
        return new AgentRevision.Tool(definition, null);
    }
}
