package com.company.hrms.astra.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

final class LoopbackHrms implements AutoCloseable {
    static final String EMPLOYEE = "RL000009";
    static final String MANAGER = "RL000003";
    static final String HRBP = "RL000007";
    static final String ADMIN = "RL000001";
    static final String OUTSIDER = "RL000010";
    static final String PHONE = "13990008877";
    static final String IDENTITY_NUMBER = "110101199001011234";
    static final String BANK_ACCOUNT = "8888999900001234";
    static final String PAY_AMOUNT = "9123.45";
    static final String AUTH_FIXTURE = "local-hrms-service-fixture";

    private static final ObjectMapper JSON = new ObjectMapper();
    private final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    private final ExecutorService threads = Executors.newCachedThreadPool();
    final CopyOnWriteArrayList<Request> requests = new CopyOnWriteArrayList<>();
    final Map<String, String> receipts = new ConcurrentHashMap<>();
    volatile Mode mode = Mode.OK;

    LoopbackHrms() throws IOException {
        server.setExecutor(threads);
        server.createContext("/adapter", this::handle);
        server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/adapter";
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            var headers = exchange.getRequestHeaders();
            var uri = exchange.getRequestURI();
            byte[] bytes = exchange.getRequestBody().readAllBytes();
            var request = new Request(exchange.getRequestMethod(), uri.getPath(), query(uri.getRawQuery()),
                    headers.getFirst("X-Rlzy-Id"), headers.getFirst("Idempotency-Key"),
                    headers.getFirst("Authorization"), bytes.length == 0 ? JSON.nullNode() : JSON.readTree(bytes));
            requests.add(request);
            if (!request.rlzyId().equals(request.query().get("rlzy_id"))
                    || !("Bearer " + AUTH_FIXTURE).equals(request.authorization())) {
                send(exchange, 403, "proxy denied");
                return;
            }
            switch (request.path()) {
                case "/adapter/who" -> identity(exchange, request.rlzyId());
                case "/adapter/subordinates" -> send(exchange, 200, "[\"" + EMPLOYEE + "\"]");
                case "/adapter/hrbp-scope" -> send(exchange, 200, """
                        {"deptIds":["dept-hr"],"departmentByRlzyId":{"RL000007":"dept-hr","RL000009":"dept-hr","RL000010":"other"}}
                        """);
                case "/adapter/read" -> read(exchange, request);
                case "/adapter/write" -> write(exchange, request);
                case "/adapter/receipts" -> lookup(exchange, request);
                default -> send(exchange, 404, "");
            }
        }
    }

    private static void identity(HttpExchange exchange, String rlzyId) throws IOException {
        String role = switch (rlzyId) {
            case ADMIN -> "ADMIN";
            case MANAGER -> "MANAGER";
            case HRBP -> "HRBP";
            case EMPLOYEE, OUTSIDER -> "EMPLOYEE";
            default -> null;
        };
        if (role == null) {
            send(exchange, 404, "");
            return;
        }
        send(exchange, 200, """
                {"rlzy_id":"%s","name":"测试人员","deptId":"dept-hr","deptName":"测试部门","roles":["%s"]}
                """.formatted(rlzyId, role));
    }

    private static void read(HttpExchange exchange, Request request) throws IOException {
        send(exchange, 200, """
                {"rlzy_id":"%s","phone":"%s","identity_number":"%s","bank_account":"%s","net_pay":%s}
                """.formatted(request.body().path("target_rlzy_id").asText(request.rlzyId()), PHONE, IDENTITY_NUMBER,
                BANK_ACCOUNT, PAY_AMOUNT));
    }

    private void write(HttpExchange exchange, Request request) throws IOException {
        switch (mode) {
            case REJECTED -> send(exchange, 422, "{\"effect\":\"none\",\"code\":\"E_RELATION\",\"detail\":\"" + PHONE + "\"}");
            case PROXY_FORBIDDEN -> send(exchange, 403, "proxy denied");
            case PROXY_TIMEOUT -> send(exchange, 408, "{\"effect\":\"none\",\"code\":\"E_RELATION\"}");
            case THROTTLED -> send(exchange, 429, "{\"effect\":\"none\",\"code\":\"E_RELATION\"}");
            case UNAVAILABLE -> send(exchange, 503, "unavailable");
            case MALFORMED -> send(exchange, 201, "{\"receiptId\":42,\"status\":\"CREATED\"}");
            case REDIRECT -> {
                exchange.getResponseHeaders().set("Location", "/adapter/read");
                send(exchange, 307, "");
            }
            case TIMEOUT_WITHOUT_RECEIPT -> partialReceipt(exchange);
            case TIMEOUT_AFTER_COMMIT, OK -> {
                String receipt = "local-" + request.effectId();
                receipts.put(request.effectId(), receipt);
                if (mode == Mode.TIMEOUT_AFTER_COMMIT) {
                    partialReceipt(exchange);
                    return;
                }
                send(exchange, 201, receipt(receipt));
            }
        }
    }

    private static void partialReceipt(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(201, 0);
        exchange.getResponseBody().write('{');
        exchange.getResponseBody().flush();
        pause();
    }

    private void lookup(HttpExchange exchange, Request request) throws IOException {
        String key = request.query().get("effectId");
        String receipt = receipts.get(key);
        if (receipt == null) {
            send(exchange, "pending".equals(key) ? 204 : 404, "");
            return;
        }
        send(exchange, 200, receipt(receipt));
    }

    private static String receipt(String value) {
        return JSON.createObjectNode().put("receiptId", value).put("status", "CREATED").toString();
    }

    private static void pause() {
        try {
            TimeUnit.SECONDS.sleep(2);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static void send(HttpExchange exchange, int status, String content) throws IOException {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            exchange.getResponseBody().write(bytes);
        }
    }

    private static Map<String, String> query(String raw) {
        var values = new LinkedHashMap<String, String>();
        for (String pair : raw.split("&")) {
            var parts = pair.split("=", 2);
            values.put(parts[0], URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
        }
        return values;
    }

    @Override
    public void close() {
        server.stop(0);
        threads.shutdownNow();
    }

    enum Mode {
        OK, REJECTED, PROXY_FORBIDDEN, PROXY_TIMEOUT, THROTTLED, UNAVAILABLE, MALFORMED, REDIRECT,
        TIMEOUT_AFTER_COMMIT, TIMEOUT_WITHOUT_RECEIPT
    }

    record Request(String method, String path, Map<String, String> query, String rlzyId, String effectId,
                   String authorization, JsonNode body) {
    }
}
