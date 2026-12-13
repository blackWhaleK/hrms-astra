package com.company.hrms.astra.server;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.company.hrms.astra.server.ServerIntegrationTest.Infrastructure;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.actuate.jdbc.DataSourceHealthIndicator;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class OperationsIntegrationTest {
    private static final String LIVENESS = "/actuator/health/liveness";
    private static final String READINESS = "/actuator/health/readiness";
    private final HttpClient client = HttpClient.newHttpClient();
    private final ObjectMapper json = new ObjectMapper();

    @Test
    @Timeout(60)
    void separatesManagementRoutesAndHidesDetailsWhenReadinessFails() throws Exception {
        try (var resources = new Infrastructure(); var gateway = new MockOpenAiGateway();
             var app = (ServletWebServerApplicationContext) SpringApplication.run(AstraServerApplication.class,
                     resources.arguments(gateway.url()))) {
            int management = app.getEnvironment().getRequiredProperty("local.management.port", Integer.class);
            int business = app.getWebServer().getPort();
            assertThat(management).isNotEqualTo(business);
            assertThat(get(business, "/api/v1/me").statusCode()).isEqualTo(401);
            assertThat(get(management, "/api/v1/me").statusCode()).isEqualTo(404);
            assertThat(get(business, LIVENESS).statusCode()).isEqualTo(404);
            assertThat(get(business, "/actuator/metrics").statusCode()).isEqualTo(404);
            for (String path : new String[]{"/actuator/env", "/actuator/configprops", "/actuator/loggers"}) {
                assertThat(get(management, path).statusCode()).isEqualTo(404);
            }

            assertProbe(management, LIVENESS, 200, "UP");
            assertProbe(management, READINESS, 200, "UP");
            var meters = get(management, "/actuator/metrics");
            assertThat(meters.statusCode()).isEqualTo(200);
            assertThat(json.readTree(meters.body()).path("names")).extracting(JsonNode::asText)
                    .contains("http.server.requests", "jvm.memory.used", "astra.runner.active", "astra.runner.queued",
                            "astra.runner.leases", "astra.sse.connections", "astra.retention.deleted");

            AvailabilityChangeEvent.publish(app, ReadinessState.REFUSING_TRAFFIC);
            assertProbe(management, READINESS, 503, "OUT_OF_SERVICE");
            assertProbe(management, LIVENESS, 200, "UP");
            AvailabilityChangeEvent.publish(app, ReadinessState.ACCEPTING_TRAFFIC);
            assertProbe(management, READINESS, 200, "UP");

            assertDatabaseOutage(app.getBean(HikariDataSource.class), management);
        }
    }

    private void assertDatabaseOutage(HikariDataSource pool, int port) throws Exception {
        // 故障注入期间单独捕获探针日志，验证只有服务端记录异常，HTTP 响应不含内部信息。
        var logger = (Logger) LoggerFactory.getLogger(DataSourceHealthIndicator.class);
        var events = new ListAppender<ILoggingEvent>();
        boolean additive = logger.isAdditive();
        events.start();
        logger.addAppender(events);
        logger.setAdditive(false);
        try {
            pool.close();
            assertProbe(port, READINESS, 503, "DOWN");
            assertProbe(port, LIVENESS, 200, "UP");
            assertThat(events.list).filteredOn(event -> event.getLevel().isGreaterOrEqual(Level.WARN))
                    .singleElement().satisfies(event -> {
                        assertThat(event.getLevel()).isEqualTo(Level.WARN);
                        assertThat(event.getThrowableProxy().getClassName()).endsWith("CannotGetJdbcConnectionException");
                    });
        } finally {
            logger.setAdditive(additive);
            logger.detachAppender(events);
            events.stop();
        }
    }

    private void assertProbe(int port, String path, int status, String state) throws Exception {
        var response = get(port, path);
        assertThat(response.statusCode()).as("%s %s", path, response.body()).isEqualTo(status);
        assertThat(json.readTree(response.body())).isEqualTo(json.createObjectNode().put("status", state));
    }

    private HttpResponse<String> get(int port, String path) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10)).GET().build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
