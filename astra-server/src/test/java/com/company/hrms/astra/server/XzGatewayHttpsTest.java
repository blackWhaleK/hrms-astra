package com.company.hrms.astra.server;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import com.company.hrms.astra.model.springai.XzGatewayModelAdapter;
import com.company.hrms.astra.model.springai.XzGatewayOptions;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.spi.model.ModelMessage;
import com.company.hrms.astra.spi.model.ModelRequest;
import com.company.hrms.astra.spi.prompt.PromptSection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class XzGatewayHttpsTest {
    private static final String SECRET = "sensitive-fixture-code";
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    @Test
    void isolatesTrustAndSendsDynamicHeadersEvenAcrossConcurrentClients(@TempDir Path directory) throws Exception {
        var defaults = SSLContext.getDefault();
        try (var gateway = new MockXzGateway(directory)) {
            var first = adapter(gateway, true);
            var second = adapter(gateway, true);
            var start = LocalDateTime.now(SHANGHAI).minusNanos(1_000_000);
            var futures = new ArrayList<CompletableFuture<Void>>();
            for (int i = 0; i < 12; i++) {
                var client = i % 2 == 0 ? first : second;
                futures.add(CompletableFuture.runAsync(() -> client.respond(request(false), delta -> {})));
            }
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();
            var end = LocalDateTime.now(SHANGHAI);
            var sequences = new HashSet<String>();
            assertThat(gateway.requests).hasSize(12);
            for (var received : gateway.requests) {
                assertThat(received.method()).isEqualTo("POST");
                var headers = received.headers();
                assertThat(headers.getFirst("reqSysId")).isEqualTo("A");
                assertThat(headers.getFirst("sourSysId")).isEqualTo("B");
                assertThat(headers.getFirst("servId")).isEqualTo("1001");
                assertThat(headers.getFirst("subServId")).isEqualTo("APP");
                assertThat(headers.getFirst("bizScenario")).isEqualTo("scenario");
                assertThat(headers.getFirst("branchId")).isEqualTo("branch");
                assertThat(headers.getFirst("userIdType")).isEqualTo("1");
                assertThat(headers.getFirst("userId")).isEqualTo("RL01");
                assertThat(headers.getFirst("info")).isEqualTo("info");
                assertThat(headers.getFirst("Authorization")).isEqualTo("Bearer " + SECRET);
                assertThat(headers.getFirst("enableThinking")).isEqualTo("true");
                String time = headers.getFirst("reqDate") + " " + headers.getFirst("reqTime");
                assertThat(LocalDateTime.parse(time, DateTimeFormatter.ofPattern("yyyyMMdd HH:mm:ss.SSS")))
                        .isBetween(start, end);
                for (var name : List.of("reqSeqNo", "globSeqNo")) {
                    assertThat(headers.getFirst(name)).matches("[a-zA-Z0-9]+");
                    assertThat(sequences.add(headers.getFirst(name))).isTrue();
                }
                assertThat(received.body().has("n") || received.body().has("top_p")).isFalse();
                assertThat(received.body().path("temperature").asDouble()).isEqualTo(0.7);
                assertThat(received.body().has("stream_options")).isFalse();
            }
            gateway.reply = new MockXzGateway.Reply(200, null, """
                    data: {"choices":[{"delta":{"content":"完成"},"finish_reason":"normal"}]}

                    data: [DONE]

                    """);
            var chunks = new ArrayList<String>();
            first.respond(request(true), chunks::add);
            assertThat(chunks).containsExactly("完成");
            assertThat(gateway.requests.get(12).body().at("/stream_options/include_usage").asBoolean()).isTrue();
            assertThatThrownBy(() -> adapter(gateway, false).respond(request(true), chunks::add))
                    .isInstanceOf(AstraException.class).hasCauseInstanceOf(SSLHandshakeException.class);
            assertThat(SSLContext.getDefault()).isSameAs(defaults);
        }
    }

    @Test
    void redactsHeadersAndBothGatewayErrorFormatsFromDiagnosticsAndLogs(@TempDir Path directory) throws Exception {
        var appender = new ListAppender<ILoggingEvent>();
        var root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        appender.start();
        root.addAppender(appender);
        try (var gateway = new MockXzGateway(directory)) {
            var client = adapter(gateway, true);
            for (var scenario : Map.of(401, "invalid_api_key", 429, "TPSExceedError", 500, "internal_error",
                    200, "BadRequest").entrySet()) {
                String error = """
                        {"code":"%s","message":"Authorization: Bearer %s"}
                        """.formatted(scenario.getValue(), SECRET);
                String body = scenario.getKey() == 429 ? error : "{\"error\":" + error + "}";
                gateway.reply = new MockXzGateway.Reply(scenario.getKey(), "9999", body);
                assertThatThrownBy(() -> client.respond(request(true), delta -> {}))
                        .isInstanceOfSatisfying(AstraException.class, failure -> {
                            assertThat(failure.code()).isEqualTo(ErrorCode.E_SEAM_MISSING);
                            var sent = gateway.requests.get(gateway.requests.size() - 1);
                            assertThat(failure.detail()).containsEntry("httpStatus", scenario.getKey())
                                    .containsEntry("gatewayCode", scenario.getValue()).containsEntry("rspCode", "9999")
                                    .containsEntry("reqSeqNo", sent.headers().getFirst("reqSeqNo"))
                                    .containsEntry("rspSeqNo", "RSP123");
                            assertThat(failure.detail().toString()).doesNotContain(SECRET, "Authorization");
                            var stack = new StringWriter();
                            failure.printStackTrace(new PrintWriter(stack));
                            assertThat(stack.toString()).doesNotContain(SECRET, "Authorization");
                        });
            }
            String normal = "{\"choices\":[{\"message\":{\"content\":\"ok\"},\"finish_reason\":\"normal\"}]}";
            for (var reply : List.of(new MockXzGateway.Reply(200, "4001", normal),
                    new MockXzGateway.Reply(500, "0000", normal))) {
                gateway.reply = reply;
                assertThatThrownBy(() -> client.respond(request(false), delta -> {})).isInstanceOf(AstraException.class);
            }
        } finally {
            root.detachAppender(appender);
            appender.stop();
        }
        assertThat(appender.list).allSatisfy(event -> {
            String message = event.getFormattedMessage();
            if (event.getThrowableProxy() != null) {
                message += ThrowableProxyUtil.asString(event.getThrowableProxy());
            }
            assertThat(message).doesNotContain(SECRET, "Authorization");
        });
    }

    private static XzGatewayModelAdapter adapter(MockXzGateway gateway, boolean skip) {
        var properties = new HashMap<String, Object>();
        properties.put("xz.base-url", gateway.url());
        properties.put("xz.ssl-skip-verify", skip);
        properties.put("xz.access-code", SECRET);
        properties.put("xz.headers.req-sys-id", "A");
        properties.put("xz.headers.sour-sys-id", "B");
        properties.put("xz.headers.sub-serv-id", "APP");
        properties.put("xz.headers.biz-scenario", "scenario");
        properties.put("xz.headers.branch-id", "branch");
        properties.put("xz.headers.info", "info");
        properties.put("xz.headers.enable-thinking", true);
        var options = new Binder(new MapConfigurationPropertySource(properties)).bind("xz", XzGatewayOptions.class).get();
        assertThat(options.toString()).doesNotContain(SECRET);
        return new XzGatewayModelAdapter(options);
    }

    private static ModelRequest request(boolean stream) {
        var safety = new PromptSection(PromptSection.Layer.CORE_SAFETY, "core", "1", "安全约束");
        return new ModelRequest("xz", List.of(safety), List.of(new ModelMessage.User("查询")),
                List.of(), stream, "RL01", "intranet");
    }
}
