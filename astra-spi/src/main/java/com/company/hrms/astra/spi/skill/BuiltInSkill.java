package com.company.hrms.astra.spi.skill;

import com.company.hrms.astra.spi.SpiChecks;

/** 由代码插件贡献的 Skill 模板，其内容来源随插件版本固定。 */
public record BuiltInSkill(SkillDef definition) {

    public BuiltInSkill {
        SpiChecks.require(definition != null, "definition");
    }
}
