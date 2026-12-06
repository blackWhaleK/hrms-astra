package com.company.hrms.astra.spi.plugin;

import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.spi.prompt.PromptSectionTemplate;
import com.company.hrms.astra.spi.skill.BuiltInSkill;
import com.company.hrms.astra.spi.tool.ToolDef;

import java.util.List;
import java.util.regex.Pattern;

/** 冻结单个插件的版本与注册贡献，便于后续生成回合工具和提示词快照。 */
public record PluginDefinition(
        String pluginId,
        String name,
        String version,
        String description,
        List<ToolDef> tools,
        List<PromptSectionTemplate> promptSections,
        List<BuiltInSkill> builtInSkills
) {
    private static final String NUMBER = "(?:0|[1-9][0-9]*)";
    private static final String PRERELEASE = "(?:" + NUMBER + "|[0-9]*[A-Za-z-][0-9A-Za-z-]*)";
    private static final Pattern SEMVER = Pattern.compile(NUMBER + "\\." + NUMBER + "\\." + NUMBER
            + "(?:-" + PRERELEASE + "(?:\\." + PRERELEASE + ")*)?"
            + "(?:\\+[0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*)?");

    public PluginDefinition {
        SpiChecks.text(pluginId, "pluginId");
        SpiChecks.text(name, "name");
        SpiChecks.require(version != null && SEMVER.matcher(version).matches(), "version");
        SpiChecks.text(description, "description");
        tools = SpiChecks.list(tools, "tools");
        promptSections = SpiChecks.list(promptSections, "promptSections");
        builtInSkills = SpiChecks.list(builtInSkills, "builtInSkills");
        SpiChecks.names(tools.stream().map(ToolDef::name).toList(), "tools.name");
        SpiChecks.names(promptSections.stream().map(PromptSectionTemplate::name).toList(), "promptSections.name");
        SpiChecks.names(builtInSkills.stream().map(skill -> skill.definition().skillId()).toList(),
                "builtInSkills.skillId");
    }

    public static PluginDefinition from(AstraPlugin plugin) {
        SpiChecks.require(plugin != null, "plugin");
        return new PluginDefinition(plugin.pluginId(), plugin.name(), plugin.version(), plugin.description(),
                plugin.tools(), plugin.promptSections(), plugin.builtInSkills());
    }
}
