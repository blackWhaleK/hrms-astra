package com.company.hrms.astra.recruit;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.recruit.config.RecruitAutoConfiguration;
import com.company.hrms.astra.recruit.config.RecruitProperties;
import com.company.hrms.astra.recruit.gateway.HttpRecruitGateway;
import com.company.hrms.astra.recruit.gateway.MockRecruitGateway;
import com.company.hrms.astra.recruit.gateway.RecruitGateway;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.junit.jupiter.api.Assertions.assertTimeout;

class HttpRecruitGatewayTest {
    private static final String HOST = "127.0.0.1";
    private static final String PATH = "/api/resumes/recent";
    private static final String TOKEN = "loopback-fixture";
    private HttpServer server;
    private String base;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(HOST, 0), 0);
        server.start();
        base = "http://" + HOST + ":" + server.getAddress().getPort() + "/api/";
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void switchesModesForwardsTrustedIdentityAndDiscardsRawOrUnlistedFields() {
        var captured = new AtomicReference<Request>();
        server.createContext(PATH, exchange -> {
            try (exchange) {
                var headers = exchange.getRequestHeaders();
                var body = new JsonMapper().readTree(exchange.getRequestBody());
                captured.set(new Request(exchange.getRequestMethod(), exchange.getRequestURI().getRawQuery(),
                        headers.getFirst("X-Rlzy-Id"), headers.getFirst("Authorization"),
                        body.path("rlzy_id").asText(), body.path("keyword").asText()));
                byte[] payload = """
                        [{"resumeId":"R1","candidateName":"周宁","phone":"13800005678","deptId":"D01",
                          "skillsSummary":"Java 13800005678 138-0000-5678 110000200001010011","identityNumber":"110000200001010011",
                          "appliedDate":"2026-12-21","jobTitle":"工程师","experienceYears":3}]
                        """.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, payload.length);
                exchange.getResponseBody().write(payload);
            }
        });
        try (var mock = open(Map.of()); var http = open(Map.of("astra.recruit.mode", "http",
                "astra.recruit.base-url", base, "astra.recruit.allowed-hosts", HOST,
                "astra.recruit.service-token", TOKEN))) {
            assertThat(mock.getBean(RecruitGateway.class)).isInstanceOf(MockRecruitGateway.class);
            var gateway = http.getBean(RecruitGateway.class);
            assertThat(gateway).isInstanceOf(HttpRecruitGateway.class);
            var resumes = gateway.recentResumes("RL+01", "Java");
            assertThat(captured.get()).isEqualTo(new Request("POST", "rlzy_id=RL%2B01", "RL+01",
                    "Bearer " + TOKEN, "RL+01", "Java"));
            assertThat(resumes).singleElement().satisfies(row -> {
                assertThat(row.maskedPhone()).isEqualTo("138****5678");
                assertThat(row.skillsSummary()).isEqualTo("Java **** **** ****");
                assertThat(row.toString()).doesNotContain("13800005678", "110000200001010011");
            });
            assertThat(http.getBean(RecruitProperties.class).toString()).doesNotContain(TOKEN);
        }
    }

    @Test
    void rejectsUntrustedOriginsAndAmbiguousUrlsBeforeSending() {
        for (String denied : new String[]{"http://127.0.0.1.example.org", "http://other@127.0.0.1",
                "http://127.0.0.1@other", "ftp://127.0.0.1", base + "?x=1", base + "#here", base + "../admin"}) {
            assertThatExceptionOfType(AstraException.class).isThrownBy(() -> new HttpRecruitGateway(settings(denied, 500)))
                    .satisfies(error -> assertThat(error.code()).isEqualTo(ErrorCode.E_FORBIDDEN));
        }
    }

    @Test
    void neverFollowsRedirectsAndOpensTheCircuitWithoutRetries() throws IOException {
        var calls = new AtomicInteger();
        var redirects = new AtomicInteger();
        server.createContext(PATH, exchange -> {
            try (exchange) {
                calls.incrementAndGet();
                exchange.getResponseHeaders().set("Location", "/forbidden");
                exchange.sendResponseHeaders(307, -1);
            }
        });
        server.createContext("/forbidden", exchange -> {
            try (exchange) {
                redirects.incrementAndGet();
                exchange.sendResponseHeaders(403, -1);
            }
        });
        try (var gateway = new HttpRecruitGateway(settings(base, 2000))) {
            for (int i = 0; i < 5; i++) {
                assertUnavailable(gateway);
            }
            assertThatExceptionOfType(AstraException.class).isThrownBy(() -> gateway.recentResumes("RL01", ""))
                    .withCauseInstanceOf(CallNotPermittedException.class);
            assertThat(calls.get()).isEqualTo(5);
            assertThat(redirects.get()).isZero();
        }
    }

    @Test
    void boundsTimeEvenWhenServerStallsAfterHeaders() throws IOException {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        server.createContext(PATH, exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 2);
                exchange.getResponseBody().write('[');
                exchange.getResponseBody().flush();
                started.countDown();
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        try (var gateway = new HttpRecruitGateway(settings(base, 500))) {
            assertTimeout(Duration.ofSeconds(2), () -> assertUnavailable(gateway));
            assertThat(started.getCount()).isZero();
        } finally {
            release.countDown();
        }
    }

    private static void assertUnavailable(RecruitGateway gateway) {
        assertThatExceptionOfType(AstraException.class).isThrownBy(() -> gateway.recentResumes("RL01", ""))
                .satisfies(error -> assertThat(error.code()).isEqualTo(ErrorCode.E_SEAM_MISSING));
    }

    private static RecruitProperties settings(String url, int timeout) {
        return new RecruitProperties(RecruitProperties.Mode.HTTP, URI.create(url), Set.of(HOST), timeout, "");
    }

    private static AnnotationConfigApplicationContext open(Map<String, Object> properties) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", properties));
        context.register(RecruitAutoConfiguration.class);
        context.refresh();
        return context;
    }

    private record Request(String method, String query, String header, String authorization, String rlzyId, String keyword) {
    }
}
