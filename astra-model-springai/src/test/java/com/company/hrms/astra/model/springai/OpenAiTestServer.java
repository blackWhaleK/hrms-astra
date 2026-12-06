package com.company.hrms.astra.model.springai;

import io.micrometer.observation.ObservationRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.ai.document.MetadataMode;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.retry.support.RetryTemplate;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

final class OpenAiTestServer implements AutoCloseable {
    static final String CHAT_PATH = "/v1/chat/completions";
    static final String EMBEDDINGS_PATH = "/v1/embeddings";
    static final JsonMapper JSON = new JsonMapper();
    private static final String CHAT_JSON = "application/json";
    private static final String SSE = "text/event-stream";
    private static final RetryTemplate NO_RETRY = RetryTemplate.builder().maxAttempts(1).build();

    private final HttpServer server;
    private final AtomicReference<JsonNode> request = new AtomicReference<>();

    OpenAiTestServer(String path, Reply reply) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(path, exchange -> respond(exchange, reply));
        server.start();
    }

    private void respond(HttpExchange exchange, Reply reply) throws IOException {
        try (exchange) {
            request.set(JSON.readTree(exchange.getRequestBody()));
            byte[] body = reply.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", reply.contentType());
            exchange.sendResponseHeaders(reply.status(), body.length);
            exchange.getResponseBody().write(body);
        }
    }

    JsonNode request() {
        return request.get();
    }

    OpenAiChatModel chat(OpenAiChatOptions options) {
        return OpenAiChatModel.builder().openAiApi(api()).defaultOptions(options)
                .retryTemplate(NO_RETRY).build();
    }

    OpenAiChatModel chatWithDefaultOptions(ChatOptions reportedOptions) {
        return new OpenAiChatModel(api(), OpenAiChatOptions.builder().build(), ToolCallingManager.builder().build(),
                NO_RETRY, ObservationRegistry.NOOP) {
            @Override
            public ChatOptions getDefaultOptions() {
                return reportedOptions;
            }
        };
    }

    OpenAiEmbeddingModel embedding(String model) {
        var options = OpenAiEmbeddingOptions.builder().model(model).build();
        return new OpenAiEmbeddingModel(api(), MetadataMode.NONE, options, NO_RETRY);
    }

    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private OpenAiApi api() {
        return OpenAiApi.builder().baseUrl(baseUrl()).apiKey("local-test-key").build();
    }

    @Override
    public void close() {
        server.stop(0);
    }

    record Reply(int status, String contentType, String body) {
        static Reply json(String body) {
            return new Reply(200, CHAT_JSON, body);
        }

        static Reply error(int status, String body) {
            return new Reply(status, CHAT_JSON, body);
        }

        static Reply stream(String... chunks) {
            var body = new StringBuilder();
            for (String chunk : chunks) {
                body.append("data: ").append(chunk.strip().replace("\n", "\ndata: ")).append("\n\n");
            }
            body.append("data: [DONE]\n\n");
            return new Reply(200, SSE, body.toString());
        }
    }
}
