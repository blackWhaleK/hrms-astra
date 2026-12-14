package com.company.hrms.astra.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

final class MockOpenAiGateway implements AutoCloseable {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final HttpServer server;
    private final Function<JsonNode, List<JsonNode>> script;
    private final AtomicInteger calls = new AtomicInteger();
    final AtomicInteger embeddingCalls = new AtomicInteger();
    final List<JsonNode> chat = new CopyOnWriteArrayList<>();
    final CountDownLatch cancellationTurnStarted = new CountDownLatch(1);
    final CountDownLatch allowCancellationTurnResponse = new CountDownLatch(1);

    MockOpenAiGateway() throws IOException {
        this(null);
    }

    MockOpenAiGateway(Function<JsonNode, List<JsonNode>> script) throws IOException {
        this.script = script;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", this::complete);
        server.start();
    }

    static MockOpenAiGateway withEmbeddings() throws IOException {
        var gateway = new MockOpenAiGateway();
        gateway.server.createContext("/v1/embeddings", gateway::embed);
        return gateway;
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private void embed(HttpExchange exchange) throws IOException {
        embeddingCalls.incrementAndGet();
        var input = JSON.readTree(exchange.getRequestBody()).path("input");
        int count = input.isArray() ? input.size() : 1;
        var result = JSON.createObjectNode().put("object", "list").put("model", "fixture-embedding");
        var rows = result.putArray("data");
        for (int index = 0; index < count; index++) {
            rows.addObject().put("object", "embedding").put("index", index).putArray("embedding").add(1.0).add(0.0);
        }
        send(exchange, "application/json", result.toString());
    }

    private void complete(HttpExchange exchange) throws IOException {
        JsonNode request = JSON.readTree(exchange.getRequestBody());
        chat.add(request);
        if (script != null) {
            sendFrames(exchange, script.apply(request));
            return;
        }
        int number = calls.getAndIncrement();
        var frames = new ArrayList<JsonNode>();
        if (number == 0) {
            frames.add(frame(tool(0, "policy", "hr_policy_search", "{\"query\":\"年假申请\",\"category\":\"leave\"}"), null));
            frames.add(frame(tool(1, "profile", "hr_my_profile", "{}"), null));
            frames.add(frame(tool(2, "payroll", "hr_payslip", "{\"pay_month\":\"2026-11\"}"), null));
            frames.add(frame(JSON.createObjectNode(), "tool_calls"));
        } else {
            if (number >= 2) {
                cancellationTurnStarted.countDown();
                try {
                    if (!allowCancellationTurnResponse.await(15, TimeUnit.SECONDS)) {
                        exchange.sendResponseHeaders(503, -1);
                        exchange.close();
                        return;
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    exchange.close();
                    return;
                }
            }
            frames.add(frame(JSON.createObjectNode().put("role", "assistant").put("content", "已核对"), null));
            frames.add(frame(JSON.createObjectNode().put("content", "制度、档案和工资条。"), null));
            frames.add(frame(JSON.createObjectNode(), "stop"));
        }
        var usage = JSON.createObjectNode().put("id", "fixture-chat").put("model", "fixture-model");
        usage.putArray("choices");
        usage.putObject("usage").put("prompt_tokens", 32).put("completion_tokens", 7).put("total_tokens", 39);
        frames.add(usage);
        sendFrames(exchange, frames);
    }

    static List<JsonNode> propose(String toolName, String args) {
        return List.of(frame(tool(0, "write", toolName, args), null), frame(JSON.createObjectNode(), "tool_calls"));
    }

    static List<JsonNode> reply(String text) {
        return List.of(frame(JSON.createObjectNode().put("role", "assistant").put("content", text), null),
                frame(JSON.createObjectNode(), "stop"));
    }

    private static void sendFrames(HttpExchange exchange, List<JsonNode> frames) throws IOException {
        var stream = new StringBuilder();
        frames.forEach(chunk -> stream.append("data: ").append(chunk).append("\n\n"));
        stream.append("data: [DONE]\n\n");
        send(exchange, "text/event-stream", stream.toString());
    }

    private static JsonNode tool(int index, String id, String name, String args) {
        var delta = JSON.createObjectNode();
        delta.putArray("tool_calls").addObject().put("index", index).put("id", id).put("type", "function")
                .putObject("function").put("name", name).put("arguments", args);
        return delta;
    }

    private static JsonNode frame(JsonNode delta, String finish) {
        var envelope = JSON.createObjectNode().put("id", "fixture-chat").put("model", "fixture-model");
        ObjectNode choice = envelope.putArray("choices").addObject().put("index", 0);
        choice.set("delta", delta);
        choice.put("finish_reason", finish);
        return envelope;
    }

    private static void send(HttpExchange exchange, String contentType, String body) throws IOException {
        try (exchange) {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", contentType + "; charset=utf-8");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    @Override public void close() { server.stop(0); }
}
