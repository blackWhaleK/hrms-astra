package com.company.hrms.astra.core;

import com.company.hrms.astra.spi.model.ModelResponse;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.Optional;
import java.util.regex.Pattern;

final class VerifierT0 {
    private static final Pattern FENCE = Pattern.compile("(?s)^\\s*\\x60\\x60\\x60(?:json)?\\s*(.*?)\\s*\\x60\\x60\\x60\\s*$");

    private VerifierT0() {
    }

    static Optional<String> correction(ModelResponse response) {
        if (response.finishReason() == ModelResponse.FinishReason.LENGTH) {
            return Optional.of("output_truncated");
        }
        if (!response.message().toolCalls().isEmpty()) {
            return Optional.empty();
        }
        String text = response.message().text().strip();
        var fence = FENCE.matcher(text);
        if (fence.matches()) {
            text = fence.group(1);
        }
        try {
            JsonNode value = CoreJson.JSON.readTree(text);
            return isToolCall(value) ? Optional.of("tool_call_as_text") : Optional.empty();
        } catch (JsonProcessingException notJson) {
            return Optional.empty();
        }
    }

    private static boolean isToolCall(JsonNode node) {
        if (node == null) {
            return false;
        }
        if (node.isArray()) {
            for (JsonNode child : node) {
                if (isToolCall(child)) {
                    return true;
                }
            }
            return false;
        }
        return node.has("tool_calls") || node.has("tool_call") || (node.has("name") && node.has("arguments"))
                || (node.has("function") && isToolCall(node.path("function")));
    }
}
