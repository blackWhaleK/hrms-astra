package com.company.hrms.astra.core;

import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.spi.hrms.HrmsGateway.WriteOperation;
import com.company.hrms.astra.spi.prompt.PromptSection;
import com.company.hrms.astra.spi.skill.SkillDef;
import com.company.hrms.astra.spi.tool.ToolCatalog;
import com.company.hrms.astra.spi.tool.ToolDef;

import java.util.List;

/** 发布后不可变的运行配置，整个回合共享同一版本及工具执行绑定。 */
public record AgentRevision(Key key, Model model, String persona, Catalog catalog,
                            List<PromptSection> staticSections) {
    public AgentRevision {
        SpiChecks.require(key != null && model != null && catalog != null, "agentRevision");
        SpiChecks.text(persona, "persona");
        staticSections = SpiChecks.list(staticSections, "staticSections");
    }

    public AgentRevision(Key key, Model model, String persona, Catalog catalog) {
        this(key, model, persona, catalog, List.of());
    }

    /** Agent 及其精确修订。 */
    public record Key(String agentId, int revision) {
        public Key {
            SpiChecks.text(agentId, "agentId");
            SpiChecks.require(revision > 0, "revision");
        }
    }

    /** 锁定模型路由、流式开关及步骤预算。 */
    public record Model(String name, boolean streaming, int maxSteps) {
        public Model {
            SpiChecks.text(name, "model");
            SpiChecks.require(maxSteps > 0, "maxSteps");
        }
    }

    /** 版本锁定的工具、插件片段及 Skill。 */
    public record Catalog(List<Tool> tools, List<PromptSection> pluginSections, List<Skill> skills) {
        public Catalog {
            tools = SpiChecks.list(tools, "tools");
            pluginSections = SpiChecks.list(pluginSections, "pluginSections");
            skills = SpiChecks.list(skills, "skills");
            new ToolCatalog(tools.stream().map(Tool::definition).toList());
            SpiChecks.require(tools.stream().noneMatch(tool -> Disclosure.builtIn(tool.definition().name())),
                    "tools.reservedName");
            SpiChecks.require(pluginSections.stream().allMatch(section ->
                    section.layer() == PromptSection.Layer.BUNDLE_SKILLS && !section.source().startsWith("skill:")), "pluginSections");
            SpiChecks.names(pluginSections.stream().map(PromptSection::source).toList(), "pluginSections.source");
            SpiChecks.names(skills.stream().map(skill -> skill.definition().skillId()).toList(), "skills.skillId");
        }
    }

    /** 工具可绑定确定的 HRMS 查单业务域。无查单适配的外部写工具使用未知结果围栏。 */
    public record Tool(ToolDef definition, WriteOperation operation) {
        public Tool {
            SpiChecks.require(definition != null, "tool.definition");
            var meta = definition.meta();
            boolean hasReceiptLookup = operation != null;
            SpiChecks.require(meta.readOnly() ? !hasReceiptLookup : hasReceiptLookup || meta.outward(), "tool.operation");
        }
    }

    /** 精确锁定 Skill 的发布版本。 */
    public record Skill(SkillDef definition, int revision) {
        public Skill {
            SpiChecks.require(definition != null && revision > 0, "skill");
        }
    }
}
