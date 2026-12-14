package com.company.hrms.astra.spi.model;

import com.company.hrms.astra.protocol.ModelPin;
import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.spi.prompt.PromptSection;
import com.company.hrms.astra.spi.tool.ToolSchema;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 单次推理的不可变输入，由运行时按当前回合锁定的版本与账本投影组装。 */
public record ModelRequest(
        String model,
        List<PromptSection> promptSections,
        List<ModelMessage> messages,
        List<ToolSchema> tools,
        boolean streamingEnabled,
        String rlzyId,
        String modelProvider
) {
    public ModelRequest(String model, List<PromptSection> promptSections, List<ModelMessage> messages,
                        List<ToolSchema> tools, boolean streamingEnabled) {
        this(model, promptSections, messages, tools, streamingEnabled, null, null);
    }

    public ModelRequest(String model, List<PromptSection> promptSections, List<ModelMessage> messages,
                        List<ToolSchema> tools, boolean streamingEnabled, String rlzyId) {
        this(model, promptSections, messages, tools, streamingEnabled, rlzyId, null);
    }

    public ModelRequest {
        SpiChecks.text(model, "model");
        promptSections = SpiChecks.list(promptSections, "promptSections");
        messages = SpiChecks.list(messages, "messages");
        tools = SpiChecks.list(tools, "tools");
        validatePromptOrder(promptSections);
        SpiChecks.names(tools.stream().map(ToolSchema::name).toList(), "tools.name");
    }

    public ModelPin pin() {
        return new ModelPin(modelProvider, model, streamingEnabled);
    }

    public ModelRequest forCompaction(List<ModelMessage> history) {
        return new ModelRequest(model, promptSections, history, List.of(), streamingEnabled, rlzyId, modelProvider);
    }

    private static void validatePromptOrder(List<PromptSection> promptSections) {
        // 稳定前缀必须包含平台安全层，并且动态上下文只能出现在最后。
        SpiChecks.require(!promptSections.isEmpty()
                && promptSections.get(0).layer() == PromptSection.Layer.CORE_SAFETY, "promptSections");
        SpiChecks.text(promptSections.get(0).text(), "core.safety");
        int previousOrder = 0;
        Set<String> bundleSources = new HashSet<>();
        for (PromptSection section : promptSections) {
            int order = section.layer().order();
            SpiChecks.require(order >= previousOrder, "promptSections");
            if (section.layer() == PromptSection.Layer.BUNDLE_SKILLS) {
                SpiChecks.require(bundleSources.add(section.source()), "promptSections.source");
            } else {
                SpiChecks.require(order != previousOrder, "promptSections");
            }
            previousOrder = order;
        }
    }
}
