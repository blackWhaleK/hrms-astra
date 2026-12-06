package com.company.hrms.astra.hr;

import com.company.hrms.astra.hr.http.DeclarativeHttpToolExecutor;
import com.company.hrms.astra.hr.http.HttpToolSpec;
import com.company.hrms.astra.hr.security.FieldMask;
import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.spi.tool.DeferLoading;
import com.company.hrms.astra.spi.tool.ReplayPolicy;
import com.company.hrms.astra.spi.tool.Sensitivity;
import com.company.hrms.astra.spi.tool.ToolInvocation;
import com.company.hrms.astra.spi.tool.ToolMeta;
import com.company.hrms.astra.spi.tool.ToolSchema;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class DeclarativeHttpToolTest {
    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;
    private static final ToolMeta READ_ONLY = metadata(true, false, Sensitivity.L2);
    private static final Actor EMPLOYEE = new Actor("RL000009", "员工", "D01", "部门", List.of("EMPLOYEE"));

    @Test
    void encodesUriComponentsAndRendersTypedJsonBeforeMaskingSelectedRecords() throws Exception {
        var request = new AtomicReference<Request>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/read", exchange -> {
            request.set(new Request(exchange.getRequestURI(), exchange.getRequestHeaders().getFirst("X-Rlzy-Id"),
                    exchange.getRequestHeaders().getFirst("Idempotency-Key"),
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            reply(exchange, 200, """
                    {"data":{"items":[[{"person":{"phone":"12345678901","identity":"123456789012345678"}},
                                       {"person":{"phone":"98765432101","identity":"234567890123456789"}}]]}}
                    """);
        });
        server.start();
        try {
            var body = JSON.objectNode().put("rlzy_id", "{{actor.rlzyId}}").put("note", "用途={{args.note}}")
                    .put("payload", "{{args.payload}}");
            var spec = new HttpToolSpec("POST", "/read/{{args.item}}", Map.of("text", "{{args.note}}"), body,
                    "$.data.items[0]", Map.of("person.phone", FieldMask.Kind.PHONE,
                    "person.identity", FieldMask.Kind.IDENTITY_NUMBER), null);
            var args = JSON.objectNode().put("item", "工牌/A").put("note", "\"&x=注入");
            args.putObject("payload").put("count", 7);
            var result = executor(server).bind(schema("ext_hr_lookup"), READ_ONLY, spec).handler()
                    .execute(new ToolInvocation("s", EMPLOYEE, "call", args, "effect-007"));

            assertThat(request.get().uri().getRawPath()).isEqualTo("/read/%E5%B7%A5%E7%89%8C%2FA");
            assertThat(request.get().uri().getRawQuery()).isEqualTo("rlzy_id=RL000009&text=%22%26x%3D%E6%B3%A8%E5%85%A5");
            assertThat(request.get().rlzyId()).isEqualTo("RL000009");
            assertThat(request.get().effectId()).isEqualTo("effect-007");
            var sent = new ObjectMapper().readTree(request.get().body());
            assertThat(sent.at("/payload/count").asInt()).isEqualTo(7);
            assertThat(sent.path("note").asText()).isEqualTo("用途=\"&x=注入");
            assertThat(result.summaryText()).contains("123****8901", "987****2101")
                    .doesNotContain("12345678901", "123456789012345678", "234567890123456789");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsRedirectsInvalidTemplatesAndForbiddenPublishedTools() throws Exception {
        var redirected = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().set("Location", base(server) + "/destination");
            reply(exchange, 302, "");
        });
        server.createContext("/destination", exchange -> {
            redirected.incrementAndGet();
            reply(exchange, 200, "{}");
        });
        server.start();
        try {
            var executor = executor(server);
            var schema = schema("ext_hr_lookup");
            var good = spec("/redirect", "$");
            assertThatExceptionOfType(AstraException.class).isThrownBy(() -> executor.bind(schema, READ_ONLY, good)
                    .handler().execute(new ToolInvocation("s", EMPLOYEE, "call", JSON.objectNode(), null)))
                    .satisfies(error -> assertThat(error.detail()).containsEntry("status", 302));
            assertThat(redirected).hasValue(0);
            assertThatExceptionOfType(AstraException.class).isThrownBy(() ->
                    new DeclarativeHttpToolExecutor(base(server), Set.of("localhost"), Duration.ofSeconds(5)))
                    .satisfies(error -> assertThat(error.code()).isEqualTo(ErrorCode.E_FORBIDDEN));
            assertThatExceptionOfType(AstraException.class).isThrownBy(() ->
                    executor.bind(schema, READ_ONLY, spec("//localhost/destination", "$")));
            assertThatExceptionOfType(AstraException.class).isThrownBy(() ->
                    executor.bind(schema, READ_ONLY, spec("/read", "$..person")));
            assertThatExceptionOfType(AstraException.class).isThrownBy(() ->
                    executor.bind(schema, READ_ONLY, spec("/read/{{actor.roles}}", "$")));
            assertThatExceptionOfType(AstraException.class).isThrownBy(() ->
                    executor.bind(schema, READ_ONLY, spec("/read/{{args.unknown}}", "$")));
            assertThatExceptionOfType(AstraException.class).isThrownBy(() ->
                    executor.bind(schema("hr_lookup"), READ_ONLY, good));
            assertThatExceptionOfType(AstraException.class).isThrownBy(() ->
                    executor.bind(schema, metadata(false, true, Sensitivity.L2), good))
                    .satisfies(error -> assertThat(error.code()).isEqualTo(ErrorCode.E_FORBIDDEN));
            assertThatExceptionOfType(AstraException.class).isThrownBy(() ->
                    executor.bind(schema, metadata(true, false, Sensitivity.L4), good))
                    .satisfies(error -> assertThat(error.code()).isEqualTo(ErrorCode.E_FORBIDDEN));
        } finally {
            server.stop(0);
        }
    }

    private static ToolSchema schema(String name) {
        var schema = JSON.objectNode().put("type", "object");
        var fields = schema.putObject("properties");
        fields.putObject("item").put("type", "string");
        fields.putObject("note").put("type", "string");
        fields.putObject("payload").put("type", "object");
        return new ToolSchema(name, "查记录", schema);
    }

    private static ToolMeta metadata(boolean readOnly, boolean outward, Sensitivity sensitivity) {
        return new ToolMeta(readOnly, false, outward, readOnly ? ReplayPolicy.SAFE : ReplayPolicy.IDEMPOTENT,
                sensitivity, Set.of(), Set.of(), DeferLoading.AUTO, ToolMeta.DEFAULT_INVALID_ARGUMENT_LIMIT);
    }

    private static HttpToolSpec spec(String path, String response) {
        return new HttpToolSpec("GET", path, Map.of(), null, response, Map.of(), null);
    }

    private static URI base(HttpServer server) {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    private static DeclarativeHttpToolExecutor executor(HttpServer server) {
        return new DeclarativeHttpToolExecutor(base(server), Set.of("127.0.0.1"), Duration.ofSeconds(5));
    }

    private static void reply(HttpExchange exchange, int status, String content) throws IOException {
        try (exchange) {
            byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private record Request(URI uri, String rlzyId, String effectId, String body) {
    }
}
