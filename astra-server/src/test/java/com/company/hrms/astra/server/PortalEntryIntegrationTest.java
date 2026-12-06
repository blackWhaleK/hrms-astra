package com.company.hrms.astra.server;

import com.company.hrms.astra.server.ServerIntegrationTest.Infrastructure;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

class PortalEntryIntegrationTest {
    private static final String BOOTSTRAP = "/api/v1/me/dev-identities";
    private static final String ME = "/api/v1/me";
    private static final String EMPLOYEE = "RL000009";
    private static final ObjectMapper JSON = new ObjectMapper();
    private final HttpClient client = HttpClient.newHttpClient();

    @Test
    @Timeout(80)
    void servesBothPortalEntriesAndBootstrapsOnlyForAnEnabledMockGateway() throws Exception {
        try (var resources = new Infrastructure(); var model = new MockOpenAiGateway()) {
            try (var mock = launch(resources, model, "mock", true, false)) {
                String base = origin(mock);
                var portal = get(base, "/", null);
                var embedded = get(base, "/?rlzy_id=" + EMPLOYEE + "&embed=1", null);
                assertThat(portal.statusCode()).isEqualTo(200);
                assertThat(portal.headers().firstValue("Content-Type").orElseThrow()).contains("text/html");
                assertThat(portal.body()).contains("Astra · 人事工作台", "id=\"app\"").isEqualTo(embedded.body());
                assertThat(embedded.statusCode()).isEqualTo(200);
                assertThat(get(base, ME, null).statusCode()).isEqualTo(401);
                assertThat(get(base, BOOTSTRAP + "/", null).statusCode()).isEqualTo(401);
                var post = request(base, BOOTSTRAP, null).POST(HttpRequest.BodyPublishers.noBody()).build();
                assertThat(client.send(post, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(401);

                var response = get(base, BOOTSTRAP, null);
                assertThat(response.statusCode()).isEqualTo(200);
                assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
                var options = JSON.readTree(response.body());
                assertThat(options).hasSize(35).allSatisfy(option -> assertThat(option.fieldNames())
                        .toIterable().containsExactlyInAnyOrder("rlzy_id", "name"));
                var profile = JSON.readTree(get(base, ME, EMPLOYEE).body());
                assertThat(profile.path("rlzy_id").asText()).isEqualTo(EMPLOYEE);
                assertThat(profile.at("/devSwitcher/identities")).isEqualTo(options);
            }
            try (var disabled = launch(resources, model, "mock", false, false)) {
                String base = origin(disabled);
                assertThat(get(base, BOOTSTRAP, null).statusCode()).isEqualTo(404);
                var profile = JSON.readTree(get(base, ME, EMPLOYEE).body());
                assertThat(profile.at("/devSwitcher/enabled").asBoolean(true)).isFalse();
                assertThat(profile.at("/devSwitcher/identities")).isEmpty();
            }
            try (var external = launch(resources, model, "http", true, true)) {
                assertThat(get(origin(external), BOOTSTRAP, null).statusCode()).isEqualTo(404);
            }
            try (var substituted = launch(resources, model, "mock", true, true)) {
                assertThat(get(origin(substituted), BOOTSTRAP, null).statusCode()).isEqualTo(404);
            }
        }
    }

    private static ServletWebServerApplicationContext launch(Infrastructure resources, MockOpenAiGateway model,
                                                             String mode, boolean enabled, boolean substituteGateway) {
        var arguments = new ArrayList<>(Arrays.asList(resources.arguments(model.url())));
        arguments.removeIf(arg -> arg.startsWith("--astra.identity.dev-switcher-enabled="));
        arguments.add("--astra.identity.dev-switcher-enabled=" + enabled);
        arguments.add("--astra.hrms.mode=" + mode);
        if (PortalEntryIntegrationTest.class.getResource("/static/index.html") == null) {
            // 纯 Java 测试使用静态夹具，有 web 产物时使用 Boot 的默认 classpath:/static/。
            arguments.add("--spring.web.resources.static-locations=classpath:/web-fixture/");
        }
        Class<?>[] sources = substituteGateway
                ? new Class<?>[] {AstraServerApplication.class, FaultingWriteGateway.Beans.class}
                : new Class<?>[] {AstraServerApplication.class};
        return (ServletWebServerApplicationContext) new SpringApplication(sources).run(arguments.toArray(String[]::new));
    }

    private static String origin(ServletWebServerApplicationContext application) {
        return "http://127.0.0.1:" + application.getWebServer().getPort();
    }

    private HttpResponse<String> get(String origin, String path, String rlzyId) throws Exception {
        return client.send(request(origin, path, rlzyId).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpRequest.Builder request(String origin, String path, String rlzyId) {
        var builder = HttpRequest.newBuilder(URI.create(origin + path)).timeout(Duration.ofSeconds(10));
        if (rlzyId != null) {
            builder.header("X-Rlzy-Id", rlzyId);
        }
        return builder;
    }
}
