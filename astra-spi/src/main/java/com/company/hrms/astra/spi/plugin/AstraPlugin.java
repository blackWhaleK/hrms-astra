package com.company.hrms.astra.spi.plugin;

import com.company.hrms.astra.spi.prompt.PromptSectionTemplate;
import com.company.hrms.astra.spi.skill.BuiltInSkill;
import com.company.hrms.astra.spi.tool.ToolDef;

import java.util.List;

/** 业务代码插件的注册契约，注册方用 PluginDefinition 校验并冻结贡献内容。 */
public interface AstraPlugin {

    String pluginId();

    String name();

    String version();

    String description();

    List<ToolDef> tools();

    default List<PromptSectionTemplate> promptSections() {
        return List.of();
    }

    default List<BuiltInSkill> builtInSkills() {
        return List.of();
    }
}
