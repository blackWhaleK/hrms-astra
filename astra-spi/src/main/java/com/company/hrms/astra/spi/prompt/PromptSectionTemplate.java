package com.company.hrms.astra.spi.prompt;

import com.company.hrms.astra.spi.SpiChecks;

/** 代码插件贡献的静态片段，只能由运行时放入 bundle.skills 层。 */
public record PromptSectionTemplate(String name, String text) {

    public PromptSectionTemplate {
        SpiChecks.text(name, "name");
        SpiChecks.text(text, "text");
        for (PromptSection.Layer layer : PromptSection.Layer.values()) {
            SpiChecks.require(!layer.sectionName().equals(name), "name");
        }
    }
}
