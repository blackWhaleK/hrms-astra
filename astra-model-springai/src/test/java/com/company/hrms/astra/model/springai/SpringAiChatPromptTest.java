package com.company.hrms.astra.model.springai;

import com.company.hrms.astra.spi.model.ModelRequest;
import com.company.hrms.astra.spi.prompt.PromptSection;
import com.company.hrms.astra.spi.tool.ToolSchema;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.openai.OpenAiChatOptions;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SpringAiChatPromptTest {
    static final String MODEL = "revision-model";
    static final ToolSchema TOOL = new ToolSchema("hr_leave_balance", "查询请假余额",
            OpenAiTestServer.JSON.createObjectNode().put("type", "object"));
    static final PromptSection SAFETY = new PromptSection(PromptSection.Layer.CORE_SAFETY, "core", "1", "安全规则");

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void forcesManualExecutionAndUsageInBothModes(boolean streaming) {
        var request = new ModelRequest(MODEL, List.of(SAFETY), List.of(), List.of(TOOL), streaming);
        var prompt = SpringAiChatPrompt.create(request);
        var options = (OpenAiChatOptions) prompt.getOptions();
        assertThat(options.getModel()).isEqualTo(MODEL);
        assertThat(options.getInternalToolExecutionEnabled()).isFalse();
        assertThat(options.getStreamUsage()).isTrue();
        assertThat(options.getN()).isOne();
        assertThat(options.getToolCallbacks()).singleElement().isInstanceOf(SchemaToolCallback.class);
    }

    @Test
    void schemaCallbackThrowsDirectlyForBothCallMethods() {
        var callback = new SchemaToolCallback(TOOL);
        var definition = callback.getToolDefinition();
        assertThat(definition.name()).isEqualTo(TOOL.name());
        assertThat(definition.description()).isEqualTo(TOOL.description());
        assertThat(definition.inputSchema()).isEqualTo(TOOL.inputSchema().toString());
        assertThatThrownBy(() -> callback.call("invalid-json"))
                .isExactlyInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> callback.call("invalid-json", new ToolContext(Map.of())))
                .isExactlyInstanceOf(UnsupportedOperationException.class);
    }
}
