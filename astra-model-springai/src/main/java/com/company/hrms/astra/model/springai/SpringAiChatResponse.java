package com.company.hrms.astra.model.springai;

import com.company.hrms.astra.spi.model.ModelMessage;
import com.company.hrms.astra.spi.model.ModelResponse;
import com.company.hrms.astra.spi.model.ModelResponse.FinishReason;
import com.company.hrms.astra.spi.model.ModelToolCall;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.EmptyUsage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;

import java.util.Locale;
import java.util.Objects;

final class SpringAiChatResponse {
    private SpringAiChatResponse() {
    }

    static ModelResponse convert(ChatResponse response) {
        if (response == null || response.getResult() == null) {
            throw SpringAiFailures.invalidResponse(SpringAiFailures.CHAT, "模型响应缺少候选结果");
        }
        return convert(response, response.getMetadata().getUsage());
    }

    static ModelResponse convertStream(ChatResponse response, Usage usage) {
        // 缺少结束信息的流可能只收到半个调用提议，禁止把这种响应交给执行层。
        if (response == null || response.getResult() == null
                || reason(response).isBlank()) {
            throw SpringAiFailures.invalidResponse(SpringAiFailures.CHAT, "模型流缺少结束信息");
        }
        return convert(response, usage);
    }

    private static ModelResponse convert(ChatResponse response, Usage usage) {
        var output = response.getResult().getOutput();
        var proposals = output.getToolCalls().stream().map(SpringAiChatResponse::proposal).toList();
        return new ModelResponse(new ModelMessage.Assistant(output.getText(), proposals),
                finishReason(reason(response)), toUsage(usage));
    }

    private static ModelToolCall proposal(AssistantMessage.ToolCall call) {
        // 原始参数即使不是合法 JSON，也交由 ToolGate 判定与恢复。
        return new ModelToolCall(call.id(), call.name(), Objects.requireNonNullElse(call.arguments(), ""));
    }

    private static String reason(ChatResponse response) {
        return Objects.requireNonNullElse(response.getResult().getMetadata().getFinishReason(), "");
    }

    private static FinishReason finishReason(String reason) {
        return switch (reason.toLowerCase(Locale.ROOT)) {
            case "stop" -> FinishReason.STOP;
            case "tool_calls", "function_call" -> FinishReason.TOOL_CALLS;
            case "length" -> FinishReason.LENGTH;
            default -> FinishReason.OTHER;
        };
    }

    private static ModelResponse.Usage toUsage(Usage usage) {
        if (usage == null || usage instanceof EmptyUsage
                || usage.getPromptTokens() == null || usage.getCompletionTokens() == null) {
            return null;
        }
        return new ModelResponse.Usage(usage.getPromptTokens(), usage.getCompletionTokens());
    }
}
