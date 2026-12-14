package com.company.hrms.astra.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

final class MockXzGateway implements AutoCloseable {
    static final String PATH = "/xzgateway/api/v1/chat";
    private static final JsonMapper JSON = new JsonMapper();
    private final HttpsServer server;
    final List<Request> requests = new CopyOnWriteArrayList<>();
    volatile Reply reply = new Reply(200, "0000", """
            {"choices":[{"message":{"content":"已切换"},"finish_reason":"normal"}],
             "usage":{"prompt_tokens":17,"completion_tokens":6}}
            """);

    MockXzGateway(Path directory) throws Exception {
        var tls = selfSigned(directory);
        server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(tls));
        server.createContext(PATH, this::respond);
        server.start();
    }

    private static SSLContext selfSigned(Path directory) throws Exception {
        // 证书故意与回环 IP 不匹配，同时覆盖私有信任链和主机名校验隔离。
        var store = directory.resolve("gateway.p12");
        var password = UUID.randomUUID().toString();
        var keytool = Path.of(System.getProperty("java.home"), "bin", "keytool");
        var process = new ProcessBuilder(keytool.toString(), "-genkeypair", "-alias", "fixture",
                "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=fixture.invalid",
                "-storetype", "PKCS12", "-keystore", store.toString(), "-storepass", password,
                "-validity", "1", "-noprompt").redirectErrorStream(true).start();
        if (process.waitFor() != 0) {
            throw new IOException("生成本机回环证书失败");
        }
        var keys = KeyStore.getInstance("PKCS12");
        try (var input = Files.newInputStream(store)) {
            keys.load(input, password.toCharArray());
        }
        var managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        managers.init(keys, password.toCharArray());
        var context = SSLContext.getInstance("TLS");
        context.init(managers.getKeyManagers(), null, null);
        return context;
    }

    String url() {
        return "https://127.0.0.1:" + server.getAddress().getPort();
    }

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            requests.add(new Request(exchange.getRequestMethod(), exchange.getRequestHeaders(),
                    JSON.readTree(exchange.getRequestBody())));
            var response = reply;
            var headers = exchange.getResponseHeaders();
            if (response.code() != null) {
                headers.set("rspCode", response.code());
            }
            headers.set("rspSeqNo", "RSP123");
            headers.set("Content-Type", response.body().startsWith("data:") ? "text/event-stream" : "application/json");
            byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(response.status(), bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    record Request(String method, Headers headers, JsonNode body) {
    }

    record Reply(int status, String code, String body) {
    }

    @Override public void close() { server.stop(0); }
}
