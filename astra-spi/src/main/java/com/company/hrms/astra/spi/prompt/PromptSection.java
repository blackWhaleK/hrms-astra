package com.company.hrms.astra.spi.prompt;

import com.company.hrms.astra.spi.SpiChecks;

/** 一次推理中已渲染的提示词分段，保留来源与修订值供审计和 Diff。 */
public record PromptSection(Layer layer, String source, String revision, String text) {

    public PromptSection {
        SpiChecks.require(layer != null, "layer");
        SpiChecks.text(source, "source");
        SpiChecks.text(revision, "revision");
        SpiChecks.require(text != null, "text");
    }

    /** 规格定义的提示词顺序，将高频变化的上下文固定在静态缓存前缀之后。 */
    public enum Layer {
        CORE_SAFETY("core.safety", 10),
        AGENT_PERSONA("agent.persona", 20),
        BUNDLE_SKILLS("bundle.skills", 30),
        RUNTIME_CONTEXT("runtime.context", 90);

        private final String sectionName;
        private final int order;

        Layer(String sectionName, int order) {
            this.sectionName = sectionName;
            this.order = order;
        }

        public String sectionName() {
            return sectionName;
        }

        public int order() {
            return order;
        }
    }
}
