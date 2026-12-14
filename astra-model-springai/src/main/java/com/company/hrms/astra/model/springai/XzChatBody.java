package com.company.hrms.astra.model.springai;

import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.spi.model.ModelMessage;
import com.company.hrms.astra.spi.model.ModelRequest;
import com.company.hrms.astra.spi.prompt.PromptSection;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.stream.Collectors;

final class XzChatBody {
    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;

    private XzChatBody() {
    }

    static String encode(ModelRequest request, XzGatewayOptions options) {
        SpiChecks.require(!request.messages().isEmpty(), "messages");
        // 按手册白名单构造，避免引入 OpenAI 的 n、推理参数或同步请求不接受的流式字段。
        var body = JSON.objectNode().put("model", request.model()).put("stream", request.streamingEnabled())
                .put("temperature", options.temperature()).put("max_completion_tokens", options.maxCompletionTokens());
        if (request.streamingEnabled() && options.includeStreamUsage()) {
            body.putObject("stream_options").put("include_usage", true);
        }
        if (!request.tools().isEmpty()) {
            var tools = body.putArray("tools");
            for (var tool : request.tools()) {
                tools.addObject().put("type", "function").putObject("function").put("name", tool.name())
                        .put("description", tool.description()).set("parameters", tool.inputSchema());
            }
        }
        var messages = body.putArray("messages");
        messages.addObject().put("role", "system").put("content", request.promptSections().stream()
                .map(PromptSection::text).collect(Collectors.joining("\n\n")));
        boolean envelope = options.toolMessageMode() == XzGatewayOptions.ToolMessageMode.USER_ENVELOPE;
        for (var message : request.messages()) {
            var item = standard(message);
            if (envelope) {
                appendEnvelope(messages, item);
            } else {
                messages.add(item);
            }
        }
        if (envelope && messages.size() % 2 != 0) {
            messages.addObject().put("role", "user").put("content", "请继续。");
        }
        return body.toString();
    }

    private static ObjectNode standard(ModelMessage message) {
        var item = JSON.objectNode();
        if (message instanceof ModelMessage.User user) {
            return item.put("role", "user").put("content", user.text());
        }
        if (message instanceof ModelMessage.Tool tool) {
            return item.put("role", "tool").put("tool_call_id", tool.toolUseId()).put("content", tool.summaryText());
        }
        var assistant = (ModelMessage.Assistant) message;
        item.put("role", "assistant").put("content", assistant.text());
        if (!assistant.toolCalls().isEmpty()) {
            var calls = item.putArray("tool_calls");
            for (var call : assistant.toolCalls()) {
                calls.addObject().put("id", call.toolUseId()).put("type", "function").putObject("function")
                        .put("name", call.name()).put("arguments", call.rawArguments());
            }
        }
        return item;
    }

    private static void appendEnvelope(ArrayNode messages, ObjectNode item) {
        // 调用和结果保留关联 ID，仅使用已裁剪的摘要。连续工具结果、纠偏和插话合为一条 user。
        boolean assistant = "assistant".equals(item.path("role").asText());
        String role = assistant ? "assistant" : "user";
        String content = item.has("tool_call_id") || item.has("tool_calls")
                ? item.toString() : item.path("content").asText();
        if (messages.size() == 1 && assistant) {
            messages.addObject().put("role", "user").put("content", "以下为先前对话。");
        }
        var last = (ObjectNode) messages.get(messages.size() - 1);
        if (role.equals(last.path("role").asText())) {
            last.put("content", last.path("content").asText() + "\n\n" + content);
        } else {
            messages.addObject().put("role", role).put("content", content);
        }
    }
}
