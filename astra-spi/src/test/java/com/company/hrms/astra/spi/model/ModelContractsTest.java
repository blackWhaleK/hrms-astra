package com.company.hrms.astra.spi.model;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.spi.prompt.PromptSection;
import com.company.hrms.astra.spi.tool.ToolSchema;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ModelContractsTest {

    private static final PromptSection SAFETY = section(PromptSection.Layer.CORE_SAFETY, "遵循工具安全规则");
    private static final PromptSection DYNAMIC = section(PromptSection.Layer.RUNTIME_CONTEXT, "当前上下文");

    @Test
    void snapshotsInputsAndOnlyPassesSchemaToTheAdapter() {
        var sections = new ArrayList<>(List.of(SAFETY, DYNAMIC));
        var messages = new ArrayList<ModelMessage>(List.of(new ModelMessage.User("查假期")));
        var schema = new ToolSchema("hr_leave_records", "查休假", JsonNodeFactory.instance.objectNode());
        var tools = new ArrayList<>(List.of(schema));
        var request = new ModelRequest("primary", sections, messages, tools, true);
        sections.clear();
        messages.clear();
        tools.clear();

        ModelAdapter adapter = (input, onTextDelta) -> {
            assertThat(input.promptSections()).containsExactly(SAFETY, DYNAMIC);
            assertThat(input.messages()).containsExactly(new ModelMessage.User("查假期"));
            assertThat(input.tools()).containsExactly(schema);
            onTextDelta.accept("正在查询");
            return new ModelResponse(new ModelMessage.Assistant("正在查询",
                    List.of(new ModelToolCall("call_1", schema.name(), "{incomplete"))),
                    ModelResponse.FinishReason.TOOL_CALLS, new ModelResponse.Usage(10, 3));
        };

        var deltas = new ArrayList<String>();
        ModelResponse response = adapter.respond(request, deltas::add);

        assertThat(deltas).containsExactly("正在查询");
        assertThat(response.message().toolCalls()).extracting(ModelToolCall::rawArguments)
                .containsExactly("{incomplete");
        assertThat(response.usage()).isEqualTo(new ModelResponse.Usage(10, 3));
    }

    @Test
    void rejectsMissingOrOutOfOrderSafetySectionsAndRepeatedTools() {
        var schema = new ToolSchema("hr_leave_records", "查休假", JsonNodeFactory.instance.objectNode());
        assertInvalid(() -> new ModelRequest("primary", List.of(DYNAMIC), List.of(), List.of(), false),
                "promptSections");
        assertInvalid(() -> new ModelRequest("primary", List.of(SAFETY, DYNAMIC,
                section(PromptSection.Layer.AGENT_PERSONA, "人设")), List.of(), List.of(), false), "promptSections");
        assertInvalid(() -> new ModelRequest("primary", List.of(section(PromptSection.Layer.CORE_SAFETY, "")),
                List.of(), List.of(), false), "core.safety");
        assertInvalid(() -> new ModelRequest("primary", List.of(SAFETY), List.of(), List.of(schema, schema), false),
                "tools.name");
    }

    @Test
    void preservesIncompleteResponsesAndRejectsAmbiguousCallIds() {
        var call = new ModelToolCall("call_1", "hr_leave_records", "");
        assertInvalid(() -> new ModelMessage.Assistant(null, List.of(call, call)), "toolCalls.toolUseId");
        assertInvalid(() -> new ModelMessage.Tool("", "hr_leave_records", "结果"), "toolUseId");
        assertInvalid(() -> new ModelMessage.Tool("call_1", "", "结果"), "toolName");
        assertThat(new ModelMessage.Tool("call_1", "hr_leave_records", "结果").toolName())
                .isEqualTo("hr_leave_records");
        assertInvalid(() -> new ModelResponse.Usage(-1, 0), "inputTokens");

        var response = new ModelResponse(new ModelMessage.Assistant(null, List.of()),
                ModelResponse.FinishReason.LENGTH, null);
        assertThat(response.message().text()).isEmpty();
        assertThat(response.finishReason()).isEqualTo(ModelResponse.FinishReason.LENGTH);
    }

    @Test
    void keepsMultipleBundleSourcesAndRejectsDuplicateSourcesAndSingletonLayers() {
        var plugin = new PromptSection(PromptSection.Layer.BUNDLE_SKILLS, "plugin", "1", "片段");
        var skill = new PromptSection(PromptSection.Layer.BUNDLE_SKILLS, "skill", "2", "技能");
        var duplicate = new PromptSection(PromptSection.Layer.BUNDLE_SKILLS, "plugin", "3", "重复来源");
        var persona = section(PromptSection.Layer.AGENT_PERSONA, "人设");
        var request = new ModelRequest("primary", List.of(SAFETY, persona, plugin, skill, DYNAMIC),
                List.of(), List.of(), true);
        assertThat(request.promptSections()).containsExactly(SAFETY, persona, plugin, skill, DYNAMIC);
        assertInvalid(() -> new ModelRequest("primary", List.of(SAFETY, plugin, duplicate),
                List.of(), List.of(), true), "promptSections.source");
        for (List<PromptSection> sections : List.of(List.of(SAFETY, SAFETY), List.of(SAFETY, persona, persona),
                List.of(SAFETY, DYNAMIC, DYNAMIC))) {
            assertInvalid(() -> new ModelRequest("primary", sections, List.of(), List.of(), true), "promptSections");
        }
    }

    private static PromptSection section(PromptSection.Layer layer, String text) {
        return new PromptSection(layer, "core", "v1", text);
    }

    private static void assertInvalid(Runnable action, String field) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(AstraException.class,
                error -> assertThat(error.detail()).containsEntry("field", field));
    }
}
