package com.company.hrms.astra.model.springai;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.spi.model.ModelMessage;
import com.company.hrms.astra.spi.model.ModelRequest;
import com.company.hrms.astra.spi.model.ModelResponse;
import com.company.hrms.astra.spi.model.ModelToolCall;
import com.company.hrms.astra.spi.prompt.PromptSection;
import com.company.hrms.astra.spi.tool.ToolSchema;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.openai.OpenAiChatOptions;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.company.hrms.astra.model.springai.OpenAiTestServer.CHAT_PATH;
import static com.company.hrms.astra.model.springai.OpenAiTestServer.Reply;
import static com.company.hrms.astra.model.springai.SpringAiChatPromptTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SpringAiModelAdapterTest {

    @Test
    void sendsTheLockedPromptAndHistoryAndReturnsOrderedBlockingToolProposals() throws IOException {
        String body = """
                {"id":"reply","model":"revision-model","choices":[{"index":0,"finish_reason":"tool_calls",
                "message":{"role":"assistant","content":null,"tool_calls":[
                  {"id":"call_1","type":"function","function":{"name":"hr_leave_balance","arguments":"{malformed"}},
                  {"id":"call_2","type":"function","function":{"name":"hr_policy","arguments":"{}"}}
                ]}}],"usage":{"prompt_tokens":19,"completion_tokens":5,"total_tokens":24}}
                """;
        try (var server = new OpenAiTestServer(CHAT_PATH, Reply.json(body))) {
            var adapter = new SpringAiModelAdapter(server.chat(OpenAiChatOptions.builder().model("global-model")
                    .temperature(0.2).internalToolExecutionEnabled(true).build()));
            var history = List.<ModelMessage>of(new ModelMessage.User("查余额"),
                    new ModelMessage.Assistant("", List.of(new ModelToolCall("old_call", TOOL.name(), "{}"))),
                    new ModelMessage.Tool("old_call", TOOL.name(), "模型可见摘要"));
            var context = new PromptSection(PromptSection.Layer.RUNTIME_CONTEXT, "core", "1", "动态上下文");
            var request = new ModelRequest(MODEL, List.of(SAFETY, context), history, List.of(TOOL), false);
            var deltas = new ArrayList<String>();

            var response = adapter.respond(request, deltas::add);

            assertThat(deltas).isEmpty();
            assertThat(response.message().text()).isEmpty();
            assertThat(response.message().toolCalls()).containsExactly(
                    new ModelToolCall("call_1", TOOL.name(), "{malformed"),
                    new ModelToolCall("call_2", "hr_policy", "{}"));
            assertThat(response.finishReason()).isEqualTo(ModelResponse.FinishReason.TOOL_CALLS);
            assertThat(response.usage()).isEqualTo(new ModelResponse.Usage(19, 5));
            assertBlockingRequest(server.request());
        }
    }

    @Test
    void aggregatesStreamedTextAndToolFragmentsAndKeepsFinalUsage() throws IOException {
        var reply = Reply.stream(
                frame("{\"role\":\"assistant\",\"content\":\"请\"}", null),
                frame("{\"content\":\"稍等\"}", null),
                frame("{\"tool_calls\":[{\"index\":0,\"id\":\"s1\",\"type\":\"function\","
                        + "\"function\":{\"name\":\"hr_leave_balance\",\"arguments\":\"{\"}}]}", null),
                frame("{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"}\"}}]}", null),
                frame("{\"tool_calls\":[{\"index\":1,\"id\":\"s2\",\"type\":\"function\","
                        + "\"function\":{\"name\":\"hr_policy\",\"arguments\":\"{}\"}}]}", null),
                frame("{}", "\"tool_calls\""),
                """
                {"id":"reply","model":"revision-model","choices":[],
                "usage":{"prompt_tokens":25,"completion_tokens":8,"total_tokens":33}}
                """);
        try (var server = new OpenAiTestServer(CHAT_PATH, reply)) {
            var adapter = adapter(server);
            var deltas = new ArrayList<String>();

            var response = adapter.respond(request(true, List.of(TOOL)), deltas::add);

            assertThat(deltas).containsExactly("请", "稍等");
            assertThat(response.message().text()).isEqualTo("请稍等");
            assertThat(response.message().toolCalls()).containsExactly(
                    new ModelToolCall("s1", TOOL.name(), "{}"), new ModelToolCall("s2", "hr_policy", "{}"));
            assertThat(response.finishReason()).isEqualTo(ModelResponse.FinishReason.TOOL_CALLS);
            assertThat(response.usage()).isEqualTo(new ModelResponse.Usage(25, 8));
            assertThat(server.request().path("stream").asBoolean()).isTrue();
            assertThat(server.request().at("/stream_options/include_usage").asBoolean()).isTrue();
        }
    }

    @Test
    void preservesTruncationAndLeavesUnreportedUsageAbsent() throws IOException {
        var reply = Reply.stream(frame("{\"role\":\"assistant\",\"content\":\"尚未\"}", null),
                frame("{}", "\"length\""));
        try (var server = new OpenAiTestServer(CHAT_PATH, reply)) {
            var response = adapter(server).respond(request(true, List.of()), delta -> {});
            assertThat(response.finishReason()).isEqualTo(ModelResponse.FinishReason.LENGTH);
            assertThat(response.message().text()).isEqualTo("尚未");
            assertThat(response.usage()).isNull();
        }
    }

    @Test
    void rejectsAStreamWithoutTerminalFinishReason() throws IOException {
        var reply = Reply.stream(frame("{\"role\":\"assistant\",\"content\":\"中断\"}", null));
        try (var server = new OpenAiTestServer(CHAT_PATH, reply)) {
            assertThatThrownBy(() -> adapter(server).respond(request(true, List.of()), delta -> {}))
                    .isInstanceOfSatisfying(AstraException.class, failure -> {
                        assertThat(failure.code()).isEqualTo(ErrorCode.E_RELATION);
                        assertThat(failure.getMessage()).contains("缺少结束信息");
                    });
        }
    }

    @Test
    void emptyAllowlistCannotFallBackToModelDefaultToolsOrWireOverrides() throws IOException {
        var reply = Reply.json("""
                {"id":"reply","model":"revision-model","choices":[{"index":0,"finish_reason":"stop",
                "message":{"role":"assistant","content":"好"}}]}
                """);
        var defaults = OpenAiChatOptions.builder().streamUsage(true)
                .toolCallbacks(new SchemaToolCallback(TOOL)).toolNames("forbidden-name")
                .extraBody(Map.of("model", "wrong-model", "tools", List.of("forbidden-tool"),
                        "stream", true, "top_k", 10, "thinking", Map.of("type", "disabled")))
                .build();
        try (var server = new OpenAiTestServer(CHAT_PATH, reply)) {
            var configuredModel = server.chat(defaults);
            var response = new SpringAiModelAdapter(configuredModel).respond(request(false, List.of()), delta -> {});
            assertThat(response.finishReason()).isEqualTo(ModelResponse.FinishReason.STOP);
            assertThat(response.message().text()).isEqualTo("好");
            assertThat(response.usage()).isNull();
            assertThat(server.request().hasNonNull("tools")).isFalse();
            assertThat(server.request().path("model").asText()).isEqualTo(MODEL);
            assertThat(server.request().path("stream").asBoolean()).isFalse();
            assertThat(server.request().has("stream_options")).isFalse();
            assertThat(defaults.getStreamUsage()).isTrue();
            assertThat(server.request().path("top_k").asInt()).isEqualTo(10);
            assertThat(server.request().at("/thinking/type").asText()).isEqualTo("disabled");
            assertThat(((OpenAiChatOptions) configuredModel.getDefaultOptions()).getToolCallbacks()).hasSize(1);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void fallsBackWhenModelReportsMissingOrPortableDefaults(boolean missingDefaults) throws IOException {
        var options = missingDefaults ? null : ChatOptions.builder().build();
        var reply = Reply.json("""
                {"choices":[{"index":0,"finish_reason":"stop","message":{"role":"assistant","content":"好"}}]}
                """);
        try (var server = new OpenAiTestServer(CHAT_PATH, reply)) {
            var adapter = new SpringAiModelAdapter(server.chatWithDefaultOptions(options));
            var response = adapter.respond(request(false, List.of()), delta -> {});
            assertThat(response.message().text()).isEqualTo("好");
            assertThat(server.request().path("model").asText()).isEqualTo(MODEL);
            assertThat(server.request().hasNonNull("tools")).isFalse();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void mapsGatewayErrorsAndKeepsTheirCauseWithoutCopyingTheResponseBody(boolean streaming) throws IOException {
        try (var server = new OpenAiTestServer(CHAT_PATH, Reply.error(401, "{\"error\":\"private diagnostic\"}"))) {
            assertThatThrownBy(() -> adapter(server).respond(request(streaming, List.of()), delta -> {}))
                    .isInstanceOfSatisfying(AstraException.class, failure -> {
                        assertThat(failure.code()).isEqualTo(ErrorCode.E_SEAM_MISSING);
                        assertThat(failure.getCause()).isNotNull();
                        assertThat(failure.getMessage()).doesNotContain("private diagnostic");
                        assertThat(failure.detail()).containsExactlyEntriesOf(Map.of("operation", "chat"));
                    });
        }
    }

    private static void assertBlockingRequest(com.fasterxml.jackson.databind.JsonNode sent) {
        assertThat(sent.path("stream").asBoolean()).isFalse();
        assertThat(sent.has("stream_options")).isFalse();
        assertThat(sent.path("model").asText()).isEqualTo(MODEL);
        assertThat(sent.path("temperature").asDouble()).isEqualTo(0.2);
        assertThat(sent.at("/messages/0/content").asText()).isEqualTo("安全规则\n\n动态上下文");
        assertThat(sent.at("/messages/1/role").asText()).isEqualTo("user");
        assertThat(sent.at("/messages/2/tool_calls/0/id").asText()).isEqualTo("old_call");
        assertThat(sent.at("/messages/3/tool_call_id").asText()).isEqualTo("old_call");
        assertThat(sent.at("/messages/3/content").asText()).isEqualTo("模型可见摘要");
        assertThat(sent.at("/tools/0/function/name").asText()).isEqualTo(TOOL.name());
        assertThat(sent.at("/tools/0/function/parameters")).isEqualTo(TOOL.inputSchema());
    }

    private static String frame(String delta, String finishReasonJson) {
        return """
                {"id":"reply","model":"revision-model","choices":[{"index":0,"delta":%s,"finish_reason":%s}]}
                """.formatted(delta, finishReasonJson);
    }

    private static ModelRequest request(boolean streaming, List<ToolSchema> tools) {
        return new ModelRequest(MODEL, List.of(SAFETY), List.of(new ModelMessage.User("查余额")), tools, streaming);
    }

    private static SpringAiModelAdapter adapter(OpenAiTestServer server) {
        return new SpringAiModelAdapter(server.chat(OpenAiChatOptions.builder().build()));
    }
}
