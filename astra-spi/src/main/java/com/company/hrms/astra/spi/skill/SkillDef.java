package com.company.hrms.astra.spi.skill;

import com.company.hrms.astra.spi.SpiChecks;

/** 可发布的 Skill 内容快照，发布层另行分配不可变修订号。 */
public record SkillDef(String skillId, String name, String description, String markdownBody,
                       ActivationMode activationMode) {

    public SkillDef {
        SpiChecks.text(skillId, "skillId");
        SpiChecks.text(name, "name");
        SpiChecks.text(description, "description");
        SpiChecks.text(markdownBody, "markdownBody");
        SpiChecks.require(activationMode != null, "activationMode");
    }
}
