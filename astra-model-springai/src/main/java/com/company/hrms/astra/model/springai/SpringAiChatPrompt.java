package com.company.hrms.astra.model.springai;

import com.company.hrms.astra.spi.model.ModelMessage;
import com.company.hrms.astra.spi.model.ModelRequest;
import com.company.hrms.astra.spi.model.ModelToolCall;
import com.company.hrms.astra.spi.prompt.PromptSection;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.ToolCallback;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

final class SpringAiChatPrompt {
    private static final String FUNCTION = "function";
    private static final String SECTION_SEPARATOR = "\n\n";

    private SpringAiChatPrompt() {
    }

    static Prompt create(ModelRequest request) {
        List<Message> messages = new ArrayList<>();
        String systemPrompt = request.promptSections().stream().map(PromptSection::text)
                .collect(Collectors.joining(SECTION_SEPARATOR));
        messages.add(new SystemMessage(systemPrompt));
        for (ModelMessage message : request.messages()) {
            messages.add(toSpringMessage(message));
        }

        List<ToolCallback> callbacks = request.tools().stream().<ToolCallback>map(SchemaToolCallback::new).toList();
        var options = OpenAiChatOptions.builder()
                .model(request.model())
                .N(1)
                .internalToolExecutionEnabled(false)
                .streamUsage(true)
                .toolCallbacks(callbacks)
                .build();
        return new Prompt(messages, options);
    }

    private static Message toSpringMessage(ModelMessage message) {
        if (message instanceof ModelMessage.User user) {
            return new UserMessage(user.text());
        }
        if (message instanceof ModelMessage.Assistant assistant) {
            return AssistantMessage.builder()
                    .content(assistant.text())
                    .toolCalls(assistant.toolCalls().stream().map(SpringAiChatPrompt::toSpringCall).toList())
                    .build();
        }
        if (message instanceof ModelMessage.Tool tool) {
            var response = new ToolResponseMessage.ToolResponse(tool.toolUseId(), tool.toolName(), tool.summaryText());
            return ToolResponseMessage.builder().responses(List.of(response)).build();
        }
        throw new IllegalArgumentException("不支持的模型消息类型");
    }

    private static AssistantMessage.ToolCall toSpringCall(ModelToolCall call) {
        return new AssistantMessage.ToolCall(call.toolUseId(), FUNCTION, call.name(), call.rawArguments());
    }
}
