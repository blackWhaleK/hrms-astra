package com.company.hrms.astra.server;

import com.company.hrms.astra.search.es7.Es7ClientConfiguration;
import com.sun.net.httpserver.HttpServer;
import org.elasticsearch.client.Request;
import org.elasticsearch.client.RestClient;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.elasticsearch.ElasticsearchRestClientAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;

class ElasticsearchAuthenticationTest {
    private static final String JSON = "application/vnd.elasticsearch+json; compatible-with=7";

    @Test
    void sendsBasicAuthAlongsideEs7HeadersForSearchAndBulk() throws IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var received = new ConcurrentHashMap<String, Map<String, List<String>>>();
        server.createContext("/", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                received.put(exchange.getRequestURI().getPath(), exchange.getRequestHeaders());
                exchange.sendResponseHeaders(200, -1);
            }
        });
        server.start();
        try (var context = new AnnotationConfigApplicationContext()) {
            context.setEnvironment(ApplicationProfilesTest.load(Map.of("SPRING_PROFILES_ACTIVE", "intranet",
                    "ES7_URIS", "http://127.0.0.1:" + server.getAddress().getPort(),
                    "ES7_USERNAME", "fixture", "ES7_PASSWORD", "test-only")));
            context.register(Es7ClientConfiguration.class, ElasticsearchRestClientAutoConfiguration.class);
            context.refresh();
            var client = context.getBean(RestClient.class);
            post(client, "/_search", "{}");
            post(client, "/_bulk", "{\"delete\":{\"_index\":\"fixture\",\"_id\":\"1\"}}\n");

            // 在接收端检查最终报文，确保认证与协议拦截器同时生效且没有重复头。
            String auth = "Basic " + Base64.getEncoder().encodeToString("fixture:test-only".getBytes(StandardCharsets.UTF_8));
            assertThat(received).containsOnlyKeys("/_search", "/_bulk");
            received.forEach((path, headers) -> {
                assertThat(headers.get("Authorization")).containsExactly(auth);
                assertThat(headers.get("Accept")).containsExactly(JSON);
                assertThat(headers.get("Content-Type")).containsExactly(path.equals("/_bulk") ? "application/x-ndjson" : JSON);
            });
        } finally {
            server.stop(0);
        }
    }

    private static void post(RestClient client, String path, String body) throws IOException {
        var request = new Request("POST", path);
        request.setJsonEntity(body);
        client.performRequest(request);
    }
}
