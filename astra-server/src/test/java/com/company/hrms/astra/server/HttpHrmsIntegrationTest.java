package com.company.hrms.astra.server;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import com.company.hrms.astra.hr.http.HttpHrmsGateway;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.server.LoopbackHrms.Mode;
import com.company.hrms.astra.server.ServerIntegrationTest.Api;
import com.company.hrms.astra.server.ServerIntegrationTest.Infrastructure;
import com.company.hrms.astra.server.ServerIntegrationTest.LiveStream;
import com.company.hrms.astra.server.identity.IdentityDirectory;
import com.company.hrms.astra.spi.hrms.HrmsGateway;
import com.company.hrms.astra.spi.hrms.HrmsGateway.ReadOperation;
import com.company.hrms.astra.spi.hrms.HrmsGateway.ReadRequest;
import com.company.hrms.astra.spi.hrms.HrmsGateway.ReceiptLookup;
import com.company.hrms.astra.spi.hrms.HrmsGateway.WriteOperation;
import com.company.hrms.astra.spi.hrms.HrmsGateway.WriteRequest;
import com.company.hrms.astra.spi.scope.DataScope;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;

import javax.sql.DataSource;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static com.company.hrms.astra.server.LoopbackHrms.*;
import static com.company.hrms.astra.server.ServerIntegrationTest.api;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class HttpHrmsIntegrationTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SELF = "/api/v1/admin/agents/hr-self-service";
    private static final String APPROVALS = "/api/v1/approvals";

    @Test
    @Timeout(65)
    void mapsRolesAndKeepsReadAndOriginalReceiptChannelsAvailableWhenWritesAreOpen() throws Exception {
        try (var resources = new Infrastructure(); var upstream = new LoopbackHrms(); var model = new MockOpenAiGateway();
             var app = launch(resources, upstream, model, "--astra.hrms.circuit-breaker.sliding-window-size=2",
                     "--astra.hrms.circuit-breaker.minimum-number-of-calls=2", "--astra.hrms.circuit-breaker.open-wait=1s",
                     "--logging.level.org.springframework.web.client=DEBUG")) {
            var directory = app.getBean(IdentityDirectory.class);
            verifyScopes(api(app), directory);
            var gateway = app.getBean(HrmsGateway.class);
            assertThat(gateway).isInstanceOf(HttpHrmsGateway.class);
            assertThat(gateway.getIdentity("RL-absent")).isEmpty();

            var appender = new ListAppender<ILoggingEvent>();
            var root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
            appender.start();
            root.addAppender(appender);
            try {
                verifyIsolatedBreakers(gateway, upstream);
            } finally {
                root.detachAppender(appender);
                appender.stop();
            }
            assertThat(appender.list).allSatisfy(event -> {
                String message = event.getFormattedMessage();
                if (event.getThrowableProxy() != null) {
                    message += ThrowableProxyUtil.asString(event.getThrowableProxy());
                }
                assertThat(message).doesNotContain(PHONE, IDENTITY_NUMBER, BANK_ACCOUNT, PAY_AMOUNT, AUTH_FIXTURE);
            });
        }
    }

    @Test
    @Timeout(80)
    void settlesRealHttpOutcomesAndBlocksSameArgumentsUntilReconciled() throws Exception {
        String arguments = JSON.createObjectNode().put("leave_type", "ANNUAL").put("reason", "测试申请")
                .put("start_date", LocalDate.now().plusDays(7).toString())
                .put("end_date", LocalDate.now().plusDays(7).toString()).toString();
        try (var resources = new Infrastructure(); var upstream = new LoopbackHrms();
             var model = new MockOpenAiGateway(request -> modelFrames(request, arguments));
             var app = launch(resources, upstream, model, "--astra.hrms.circuit-breaker.minimum-number-of-calls=10")) {
            var client = api(app);
            var db = JdbcClient.create(app.getBean(DataSource.class));
            publishWriteAgent(client);

            var rejected = submitApproved(client, upstream, Mode.REJECTED);
            assertThat(rejected.outcome()).isEqualTo("E_RELATION");
            assertThat(settled(db, rejected.session())).isEqualTo("failed");
            assertThat(upstream.requests.stream().filter(HttpHrmsIntegrationTest::lookup)).isEmpty();

            var recovered = submitApproved(client, upstream, Mode.TIMEOUT_AFTER_COMMIT);
            assertThat(recovered.outcome()).isEmpty();
            assertThat(settled(db, recovered.session())).isEqualTo("ok");
            assertThat(recovered.summary()).contains("local-");

            var unknown = submitApproved(client, upstream, Mode.UNAVAILABLE);
            assertThat(unknown.outcome()).isEqualTo("E_VERIFICATION_REQUIRED");
            assertThat(settled(db, unknown.session())).isEqualTo("unknown");
            var timedOut = submitApproved(client, upstream, Mode.TIMEOUT_WITHOUT_RECEIPT);
            assertThat(timedOut.outcome()).isEqualTo("E_VERIFICATION_REQUIRED");
            assertThat(settled(db, timedOut.session())).isEqualTo("unknown");
            String key = unknown.session().substring(unknown.session().lastIndexOf('/') + 1);
            assertThat(db.sql("SELECT kind FROM decisions_index WHERE session_key = :key AND status = 'PENDING'")
                    .param("key", key).query(String.class).list()).containsExactly("UNKNOWN_OUTCOME");
            var writes = upstream.requests.stream().filter(HttpHrmsIntegrationTest::write).toList();
            assertThat(writes).hasSize(4).allSatisfy(request -> {
                assertThat(request.rlzyId()).isEqualTo(EMPLOYEE);
                assertThat(request.body().path("effectId").asText()).isEqualTo(request.effectId());
                assertThat(request.body().path("rlzy_id").asText()).isEqualTo(EMPLOYEE);
            });
            assertThat(upstream.requests.stream().filter(HttpHrmsIntegrationTest::lookup)
                    .map(request -> request.query().get("effectId")))
                    .containsExactly(writes.get(1).effectId(), writes.get(2).effectId(), writes.get(3).effectId());
            try (var stream = new LiveStream(client.stream(unknown.session(), unknown.lastSeq(), null, EMPLOYEE))) {
                send(client, unknown.session());
                assertThat(toolResult(stream).at("/data/errorCode").asText()).isEqualTo("E_VERIFICATION_REQUIRED");
            }
            assertThat(upstream.requests.stream().filter(HttpHrmsIntegrationTest::write)).hasSize(4);
            verifyUnexpectedWriteReplies(app.getBean(HrmsGateway.class), upstream);
        }
    }

    private static void verifyUnexpectedWriteReplies(HrmsGateway gateway, LoopbackHrms upstream) {
        for (Mode mode : List.of(Mode.PROXY_FORBIDDEN, Mode.PROXY_TIMEOUT, Mode.THROTTLED, Mode.MALFORMED, Mode.REDIRECT)) {
            upstream.mode = mode;
            int requests = upstream.requests.size();
            String key = "uncertain-" + mode.name();
            assertThat(failure(gateway, key).code()).isEqualTo(ErrorCode.E_SEAM_MISSING);
            assertThat(upstream.requests.subList(requests, upstream.requests.size())).singleElement().satisfies(request -> {
                assertThat(write(request)).isTrue();
                assertThat(request.effectId()).isEqualTo(key);
            });
        }
    }

    private static void verifyScopes(Api client, IdentityDirectory directory) throws Exception {
        for (String id : List.of(EMPLOYEE, MANAGER, HRBP, ADMIN)) {
            assertThat(client.get("/api/v1/me", id, 200).path("rlzy_id").asText()).isEqualTo(id);
        }
        var self = directory.find(EMPLOYEE).orElseThrow().scope();
        var team = directory.find(MANAGER).orElseThrow().scope();
        var hrbp = directory.find(HRBP).orElseThrow().scope();
        assertThat(self.kind()).isEqualTo(DataScope.Kind.SELF);
        assertThat(self.allowsTarget(OUTSIDER)).isFalse();
        assertThat(team.allowsTarget(EMPLOYEE)).isTrue();
        assertThat(team.allowsTarget(OUTSIDER)).isFalse();
        assertThat(hrbp.kind()).isEqualTo(DataScope.Kind.DEPT_SET);
        assertThat(hrbp.allowsTarget(EMPLOYEE)).isTrue();
        assertThat(hrbp.allowsTarget(OUTSIDER)).isFalse();
        assertThat(hrbp.allowsDepartment("dept-hr")).isTrue();
        assertThat(directory.find(ADMIN).orElseThrow().scope().allowsTarget(OUTSIDER)).isTrue();
    }

    private static void verifyIsolatedBreakers(HrmsGateway gateway, LoopbackHrms upstream) throws Exception {
        assertThat(gateway.read(new ReadRequest(EMPLOYEE, ReadOperation.PAYSLIP, EMPLOYEE, JSON.createObjectNode()))
                .path("net_pay").decimalValue()).isEqualByComparingTo(PAY_AMOUNT);
        upstream.mode = Mode.TIMEOUT_AFTER_COMMIT;
        String key = "original+/?=key";
        assertThat(failure(gateway, key).code()).isEqualTo(ErrorCode.E_SEAM_MISSING);
        upstream.mode = Mode.UNAVAILABLE;
        assertThat(failure(gateway, "unavailable").code()).isEqualTo(ErrorCode.E_SEAM_MISSING);
        assertThat(failure(gateway, "blocked").getCause()).isInstanceOf(CallNotPermittedException.class);
        assertThat(upstream.requests.stream().filter(HttpHrmsIntegrationTest::write).map(LoopbackHrms.Request::effectId))
                .containsExactly(key, "unavailable");
        assertThat(gateway.findReceiptByIdempotencyKey(new ReceiptLookup(EMPLOYEE, WriteOperation.LEAVE_APPLY, key)))
                .get().extracting(HrmsGateway.WriteReceipt::receiptId).isEqualTo("local-" + key);
        for (String pending : List.of("pending", "absent")) {
            assertThat(gateway.findReceiptByIdempotencyKey(new ReceiptLookup(EMPLOYEE, WriteOperation.LEAVE_APPLY, pending))).isEmpty();
        }
        assertThat(gateway.getIdentity(EMPLOYEE)).isPresent();
        Thread.sleep(1_100);
        upstream.mode = Mode.OK;
        for (String probe : List.of("probe-a", "probe-b", "closed")) {
            assertThat(gateway.write(writeRequest(probe)).receiptId()).isEqualTo("local-" + probe);
        }
    }

    private static AstraException failure(HrmsGateway gateway, String key) {
        return catchThrowableOfType(AstraException.class, () -> gateway.write(writeRequest(key)));
    }

    private static WriteRequest writeRequest(String key) {
        return new WriteRequest(EMPLOYEE, WriteOperation.LEAVE_APPLY, EMPLOYEE, key,
                JSON.createObjectNode().put("reason", PHONE));
    }

    private static ConfigurableApplicationContext launch(Infrastructure resources, LoopbackHrms upstream,
                                                          MockOpenAiGateway model, String... overrides) {
        var args = new ArrayList<>(List.of(resources.arguments(model.url())));
        args.addAll(List.of("--astra.hrms.mode=http", "--astra.hrms.base-url=" + upstream.url(),
                "--astra.hrms.allowed-hosts=127.0.0.1", "--astra.hrms.paths.identity=/who",
                "--astra.hrms.timeout-ms=350", "--astra.hrms.auth.token=" + AUTH_FIXTURE));
        args.addAll(List.of(overrides));
        return SpringApplication.run(AstraServerApplication.class, args.toArray(String[]::new));
    }

    private static List<JsonNode> modelFrames(JsonNode request, String arguments) {
        var last = request.path("messages").get(request.path("messages").size() - 1);
        return "tool".equals(last.path("role").asText()) ? MockOpenAiGateway.reply("已处理。")
                : MockOpenAiGateway.propose("hr_leave_apply", arguments);
    }

    private static void publishWriteAgent(Api client) throws Exception {
        client.post("/api/v1/admin/approval-groups", ADMIN, "{\"groupId\":\"http-test\",\"name\":\"HTTP 验收\"}", 201);
        client.post("/api/v1/admin/approval-groups/http-test/members", ADMIN, "{\"rlzy_id\":\"" + HRBP + "\"}", 200);
        client.post("/api/v1/admin/approval-rules", ADMIN,
                "{\"ruleId\":\"http-test\",\"groupId\":\"http-test\",\"toolName\":\"hr_leave_apply\"}", 201);
        var current = client.get(SELF, ADMIN, 200);
        var draft = client.put(SELF + "/draft", ADMIN, """
                {"expectedUpdatedAt":%s,"draft":{"persona":"HTTP 验收","primaryModel":"fixture-model",
                 "maxSteps":8,"streaming":true,"tools":["hr_leave_apply"],"skills":[]}}
                """.formatted(current.get("updatedAt")), 200);
        client.post(SELF + "/publish", ADMIN, "{\"expectedUpdatedAt\":" + draft.get("updatedAt")
                + ",\"changelog\":\"HTTP 验收\"}", 200);
    }

    private static Result submitApproved(Api client, LoopbackHrms upstream, Mode mode) throws Exception {
        String id = client.post("/api/v1/sessions", EMPLOYEE, "{\"agentId\":\"hr-self-service\"}", 201)
                .path("sessionKey").asText();
        String path = "/api/v1/sessions/" + id;
        try (var stream = new LiveStream(client.stream(path, 0, null, EMPLOYEE))) {
            send(client, path);
            stream.await("ledger", row -> "turn/end".equals(row.path("type").asText())
                    && "parked".equals(row.at("/data/reason").asText()));
            var decision = client.get(APPROVALS, HRBP, 200).get(0);
            upstream.mode = mode;
            client.post(APPROVALS + "/" + decision.path("decisionId").asText() + "/answer", HRBP,
                    "{\"approve\":true,\"expectedRevision\":1}", 200);
            var result = toolResult(stream);
            var end = stream.await("ledger", row -> "turn/end".equals(row.path("type").asText()));
            return new Result(path, result.at("/data/errorCode").asText(), result.at("/data/summaryText").asText(),
                    end.data().path("seq").asLong());
        }
    }

    private static JsonNode toolResult(LiveStream stream) throws Exception {
        return stream.await("ledger", row -> "tool/result".equals(row.path("type").asText())).data();
    }

    private static void send(Api client, String path) throws Exception {
        client.post(path + "/messages", EMPLOYEE, """
                {"text":"测试请假","clientId":"http-test","commandId":"%s"}
                """.formatted(UUID.randomUUID()), 202);
    }

    private static String settled(JdbcClient db, String path) {
        return DatabaseJson.read(db.sql("SELECT data FROM events WHERE session_key = :key AND type = 'effect/settled'")
                .param("key", path.substring(path.lastIndexOf('/') + 1)).query(String.class).single()).path("outcome").asText();
    }

    private static boolean write(LoopbackHrms.Request request) { return request.path().endsWith("/write"); }

    private static boolean lookup(LoopbackHrms.Request request) { return request.path().endsWith("/receipts"); }

    private record Result(String session, String outcome, String summary, long lastSeq) {
    }
}
