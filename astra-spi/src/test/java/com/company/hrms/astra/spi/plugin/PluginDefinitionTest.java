package com.company.hrms.astra.spi.plugin;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.spi.prompt.PromptSection;
import com.company.hrms.astra.spi.prompt.PromptSectionTemplate;
import com.company.hrms.astra.spi.skill.ActivationMode;
import com.company.hrms.astra.spi.skill.BuiltInSkill;
import com.company.hrms.astra.spi.skill.SkillDef;
import com.company.hrms.astra.spi.tool.ToolDef;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PluginDefinitionTest {

    @Test
    void capturesTheRegisteredPluginVersionAndOptionalContributions() {
        var plugin = new TestPlugin(new ArrayList<>(), new ArrayList<>());
        plugin.promptSections().add(new PromptSectionTemplate("profile.rules", "查档案规则"));
        plugin.builtInSkills().add(builtInSkill());
        PluginDefinition snapshot = PluginDefinition.from(plugin);
        plugin.promptSections().clear();
        plugin.builtInSkills().clear();

        assertThat(snapshot.pluginId()).isEqualTo("hrms.profile");
        assertThat(snapshot.version()).isEqualTo("1.0.0-rc.1+build.2");
        assertThat(snapshot.promptSections()).extracting(PromptSectionTemplate::name).containsExactly("profile.rules");
        assertThat(snapshot.builtInSkills()).containsExactly(builtInSkill());
        assertThat(snapshot.tools()).isEmpty();
    }

    @Test
    void rejectsInvalidVersionsAndDuplicatePluginContributions() {
        var fragment = new PromptSectionTemplate("profile.rules", "查档案规则");
        assertInvalid(() -> new PluginDefinition("hrms.profile", "档案", "1.0.0-01", "档案插件",
                List.of(), List.of(), List.of()), "version");
        assertInvalid(() -> PluginDefinition.from(new TestPlugin(List.of(fragment, fragment), List.of())),
                "promptSections.name");
        assertInvalid(() -> PluginDefinition.from(new TestPlugin(List.of(), List.of(builtInSkill(), builtInSkill()))),
                "builtInSkills.skillId");
    }

    @Test
    void protectsPromptLayerNamesAndPreservesSkillActivation() {
        assertThat(Arrays.stream(PromptSection.Layer.values()).map(PromptSection.Layer::sectionName))
                .containsExactly("core.safety", "agent.persona", "bundle.skills", "runtime.context");
        assertThat(Arrays.stream(PromptSection.Layer.values()).map(PromptSection.Layer::order))
                .containsExactly(10, 20, 30, 90);
        assertInvalid(() -> new PromptSectionTemplate("core.safety", "覆盖平台规则"), "name");
        assertInvalid(() -> new PromptSectionTemplate("runtime.context", "替换运行时信息"), "name");
        assertInvalid(() -> new SkillDef("leave", "休假", "休假规则", " ", ActivationMode.ALWAYS), "markdownBody");
        assertThat(builtInSkill().definition().activationMode()).isEqualTo(ActivationMode.ON_DEMAND);
    }

    private static BuiltInSkill builtInSkill() {
        return new BuiltInSkill(new SkillDef("leave", "休假", "休假规则", "先查余额", ActivationMode.ON_DEMAND));
    }

    private static void assertInvalid(Runnable action, String field) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(AstraException.class,
                error -> assertThat(error.detail()).containsEntry("field", field));
    }

    private record TestPlugin(List<PromptSectionTemplate> promptSections, List<BuiltInSkill> builtInSkills)
            implements AstraPlugin {

        @Override
        public String pluginId() {
            return "hrms.profile";
        }

        @Override
        public String name() {
            return "档案";
        }

        @Override
        public String version() {
            return "1.0.0-rc.1+build.2";
        }

        @Override
        public String description() {
            return "档案插件";
        }

        @Override
        public List<ToolDef> tools() {
            return List.of();
        }
    }
}
