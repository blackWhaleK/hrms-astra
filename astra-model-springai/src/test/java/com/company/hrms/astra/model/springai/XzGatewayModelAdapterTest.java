package com.company.hrms.astra.model.springai;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.spi.model.ModelMessage;
import com.company.hrms.astra.spi.model.ModelRequest;
import com.company.hrms.astra.spi.model.ModelResponse;
import com.company.hrms.astra.spi.model.ModelToolCall;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;

import static com.company.hrms.astra.model.springai.OpenAiTestServer.Reply;
import static com.company.hrms.astra.model.springai.SpringAiChatPromptTest.*;
import static com.company.hrms.astra.model.springai.XzGatewayOptions.ToolMessageMode.*;
import static com.company.hrms.astra.spi.model.ModelResponse.FinishReason.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class XzGatewayModelAdapterTest {
    private static final String PATH = "/custom/chat";
    private static final String SECRET = "fixture-secret";
    private static final List<ModelMessage> HISTORY = List.of(new ModelMessage.User("查余额"),
            new ModelMessage.Assistant("", List.of(new ModelToolCall("a", TOOL.name(), "{}"),
                    new ModelToolCall("b", TOOL.name(), "{}"))),
            new ModelMessage.Tool("a", TOOL.name(), "摘要甲"), new ModelMessage.Tool("b", TOOL.name(), "摘要乙"),
            new ModelMessage.User("只看本月"));

    @Test
    void mergesInterleavedCallsInIndexOrderAndReadsUsageAfterFinish() throws Exception {
        var reply = Reply.stream("""
                {"choices":[{"delta":{"content":"请","reasoning_content":"隐藏"}}]}
                """, """
                {"choices":[{"delta":{"content":"稍等","tool_calls":[
                 {"index":1,"id":"b","function":{"name":"second","arguments":"{"}},
                 {"index":0,"id":"a","function":{"name":"hr_","arguments":"{"}}]}}]}
                """, """
                {"choices":[{"delta":{"tool_calls":[
                 {"index":0,"function":{"name":"leave","arguments":"}"}},
                 {"index":1,"function":{"arguments":"}"}}]},"finish_reason":"tool_calls"}]}
                """, """
                {"choices":[],"usage":{"prompt_tokens":11,"completion_tokens":4}}
                """);
        try (var server = new OpenAiTestServer(PATH, reply)) {
            var chunks = new ArrayList<String>();
            var result = adapter(server, true).respond(request(true), chunks::add);
            assertThat(chunks).containsExactly("请", "稍等");
            assertThat(result.message().text()).isEqualTo("请稍等");
            assertThat(result.finishReason()).isEqualTo(TOOL_CALLS);
            assertThat(result.message().toolCalls()).containsExactly(
                    new ModelToolCall("a", "hr_leave", "{}"), new ModelToolCall("b", "second", "{}"));
            assertThat(result.usage()).isEqualTo(new ModelResponse.Usage(11, 4));
            var sent = server.request();
            assertThat(sent.at("/stream_options/include_usage").booleanValue()).isTrue();
            assertThat(sent.at("/messages/2/tool_calls/0/function/arguments").textValue()).isEqualTo("{}");
            assertThat(sent.at("/messages/3/role").textValue()).isEqualTo("tool");
            assertThat(sent.at("/messages/3/tool_call_id").textValue()).isEqualTo("a");
            assertThat(sent.at("/tools/0/function/parameters").isObject()).isTrue();
            assertThat(sent.path("model").textValue()).isEqualTo(MODEL);
            assertThat(sent.has("n") || sent.has("top_p")).isFalse();
        }
    }

    @Test
    void synthesizesLegacyCallIdAndGroupsAdjacentToolResultsWithSteer() throws Exception {
        var reply = Reply.json("""
                {"choices":[{"message":{"function_call":{"name":"hr_leave","arguments":"{}"}},
                 "finish_reason":"function_call"}],"usage":{"prompt_tokens":4,"completion_tokens":2}}
                """);
        try (var server = new OpenAiTestServer(PATH, reply)) {
            var result = adapter(server, false).respond(request(false), delta -> { throw new AssertionError(delta); });
            assertThat(result.message().toolCalls()).singleElement().satisfies(call -> {
                assertThat(call.toolUseId()).isNotBlank();
                assertThat(call.name()).isEqualTo("hr_leave");
                assertThat(call.rawArguments()).isEqualTo("{}");
            });
            assertThat(result.usage()).isEqualTo(new ModelResponse.Usage(4, 2));
            assertThat(server.request().has("stream_options")).isFalse();
            var messages = server.request().path("messages");
            assertThat(messages).extracting(node -> node.path("role").asText())
                    .containsExactly("system", "user", "assistant", "user");
            assertThat(messages.get(2).path("content").asText()).contains("tool_calls", TOOL.name());
            assertThat(messages.get(3).path("content").asText()).contains("摘要甲", "摘要乙", "只看本月");
        }
    }

    @Test
    void keepsSynchronousToolArgumentsVerbatimUntilToolGateValidation() throws Exception {
        var reply = Reply.json("""
                {"choices":[{"message":{"tool_calls":[{"id":"x1","type":"function",
                 "function":{"name":"query","arguments":"{malformed"}}]},"finish_reason":"tool_calls"}]}
                """);
        try (var server = new OpenAiTestServer(PATH, reply)) {
            var response = adapter(server, true).respond(request(false), delta -> {});
            assertThat(response.message().toolCalls()).containsExactly(new ModelToolCall("x1", "query", "{malformed"));
        }
    }

    @Test
    void acceptsStreamedLegacyCallWithoutUsage() throws Exception {
        var reply = Reply.stream("""
                {"choices":[{"delta":{"function_call":{"name":"hr_leave","arguments":"{"}}}]}
                """, """
                {"choices":[{"delta":{"function_call":{"arguments":"}"}},"finish_reason":"function_call"}]}
                """);
        try (var server = new OpenAiTestServer(PATH, reply)) {
            var result = adapter(server, false).respond(request(true), delta -> {});
            assertThat(result.message().toolCalls().get(0).rawArguments()).isEqualTo("{}");
            assertThat(result.usage()).isNull();
            assertThat(server.request().has("stream_options")).isFalse();
        }
    }

    @Test
    void finalSafetyFlagDiscardsEarlierToolFragmentsAndProvidesFallback() throws Exception {
        var reply = Reply.stream("""
                {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"name":"hr_leave"}}]}}]}
                """, """
                {"choices":[{"flag":1,"delta":{},"finish_reason":"tool_calls"}]}
                """);
        try (var server = new OpenAiTestServer(PATH, reply)) {
            var chunks = new ArrayList<String>();
            var response = adapter(server, true).respond(request(true), chunks::add);
            assertThat(response.finishReason()).isEqualTo(STOP);
            assertThat(response.message().text()).isNotBlank();
            assertThat(response.message().toolCalls()).isEmpty();
            assertThat(chunks).containsExactly(response.message().text());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"normal", "stop", "length", "content_filter", "safe"})
    void preservesGatewayTextAndFinishSemantics(String reason) throws Exception {
        var reply = Reply.json("""
                {"choices":[{"message":{"content":"请换个问题"},"finish_reason":"%s"}]}
                """.formatted(reason));
        try (var server = new OpenAiTestServer(PATH, reply)) {
            var result = adapter(server, true).respond(request(false), delta -> {});
            assertThat(result.message().text()).isEqualTo("请换个问题");
            var expected = switch (reason) {
                case "content_filter" -> OTHER;
                case "length" -> LENGTH;
                default -> STOP;
            };
            assertThat(result.finishReason()).isEqualTo(expected);
        }
    }

    @ParameterizedTest
    @ValueSource(doubles = {0, -0.1, 1.1, Double.NaN})
    void rejectsInvalidTemperatureBeforeNetworkAccess(double temperature) {
        assertThatThrownBy(() -> options("http://127.0.0.1", temperature, true))
                .isInstanceOfSatisfying(AstraException.class, ex -> assertThat(ex.detail()).containsEntry("field", "temperature"));
    }

    @Test
    void rejectsIncompleteStreamAndInlineErrors() throws Exception {
        for (var reply : List.of(Reply.stream("{\"choices\":[{\"delta\":{\"content\":\"半帧\"}}]}"),
                Reply.stream("{\"error\":{\"code\":\"invalid_request\"}}"),
                Reply.json("{\"code\":\"AuthenticateFailed\"}"))) {
            try (var server = new OpenAiTestServer(PATH, reply)) {
                assertThatThrownBy(() -> adapter(server, true).respond(request(true), delta -> {}))
                        .isInstanceOfSatisfying(AstraException.class, ex -> assertThat(ex.code()).isEqualTo(ErrorCode.E_SEAM_MISSING));
            }
        }
    }

    private static ModelRequest request(boolean stream) {
        return new ModelRequest(MODEL, List.of(SAFETY), HISTORY, List.of(TOOL), stream, "RL01", "intranet");
    }

    private static XzGatewayModelAdapter adapter(OpenAiTestServer server, boolean usage) {
        return new XzGatewayModelAdapter(options(server.baseUrl(), 1.0, usage));
    }

    private static XzGatewayOptions options(String url, double temperature, boolean usage) {
        var headers = new XzGatewayOptions.Headers("sys", "source", "1001", "sub", "scenario", null, "1", null, false);
        return new XzGatewayOptions(url, PATH, false, 5000, SECRET, temperature, 512, usage,
                usage ? OPENAI_TOOL : USER_ENVELOPE, headers);
    }
}
