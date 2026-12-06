package com.company.hrms.astra.server;

import com.company.hrms.astra.hr.http.HttpToolSpec;
import com.company.hrms.astra.hr.revision.HrExtensionCatalog;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.spi.tool.DeferLoading;
import com.company.hrms.astra.spi.tool.ReplayPolicy;
import com.company.hrms.astra.spi.tool.Sensitivity;
import com.company.hrms.astra.spi.tool.ToolMeta;
import com.company.hrms.astra.spi.tool.ToolSchema;
import com.company.hrms.astra.store.pg.PgExtensionCatalog;
import com.company.hrms.astra.store.pg.PgExtensionCatalog.Publication;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ApplicationContext;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.HttpClientErrorException;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class ServerIntegrationTest {
    private static final String EMPLOYEE = "RL000009";
    private static final String ADMIN = "RL000001";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Duration TIMEOUT = Duration.ofSeconds(20);
    private static final String GROUPS = "/api/v1/admin/approval-groups";
    private static final String RULES = "/api/v1/admin/approval-rules";
    private static final String WRITE_TOOL = "ext_hr_certificate_apply";
    private static final String CONFIGURED_ADMIN = "RL000010";
    private static final String SELF_SERVICE = "hr-self-service";
    private static final String APPROVALS = "/api/v1/approvals";
    private static final String HRBP = "RL000007";
    private static final String PHONE = "13600009999";

    @Test
    @Timeout(100)
    void servesTheReadOnlyConversationWithDurableReplayAndOwnerOnlyPayroll() throws Exception {
        try (var resources = new Infrastructure(); var gateway = new MockOpenAiGateway();
             var application = SpringApplication.run(AstraServerApplication.class, resources.arguments(gateway.url()))) {
            int port = ((ServletWebServerApplicationContext) application).getWebServer().getPort();
            var client = new Api(port);
            verifyIdentity(client);
            var created = client.post("/api/v1/sessions", EMPLOYEE, """
                    {"agentId":"hr-self-service","title":"只读验收"}
                    """, 201);
            String key = created.path("sessionKey").asText();
            String session = "/api/v1/sessions/" + key;
            assertThat(client.get(session, EMPLOYEE, 200).path("title").asText()).isEqualTo("只读验收");
            assertThat(client.get("/api/v1/sessions", EMPLOYEE, 200)).hasSize(1);
            assertThat(client.get("/api/v1/sessions", ADMIN, 200)).isEmpty();
            assertThat(client.get(session, ADMIN, 403).path("code").asText()).isEqualTo("E_FORBIDDEN");

            var result = runConversation(client, session);
            assertThat(result.lines().toString()).contains("text_delta", "已核对", "hr_policy_search", "hr_my_profile",
                    "hr_payslip", "请在界面查看", "turn/end").doesNotContain("net_pay", "gross_pay", "00000000009");
            assertThat(result.ids()).isSorted().doesNotHaveDuplicates().startsWith(1L);
            assertThat(gateway.chat).hasSize(2);
            assertThat(gateway.chat.get(1).toString()).contains("年假与调休管理办法", "000****0009", "请在界面查看")
                    .doesNotContain("net_pay", "gross_pay", "00000000009");
            verifyDetailsAndTrace(client, session);
            verifyReplayAndCancellation(client, session, result, gateway);
        }
    }

    @Test
    @Timeout(100)
    void protectsApprovalAdministrationAndRejectsAnAuditedChangeThatWouldBreakCoverage() throws Exception {
        try (var resources = new Infrastructure(); var gateway = new MockOpenAiGateway();
             var application = SpringApplication.run(AstraServerApplication.class, resources.arguments(gateway.url()))) {
            int port = ((ServletWebServerApplicationContext) application).getWebServer().getPort();
            var client = new Api(port);
            verifyApprovalGroupManagement(client);

            var catalog = application.getBean(HrExtensionCatalog.class);
            assertThatExceptionOfType(AstraException.class).isThrownBy(() -> publishWriteTool(catalog))
                    .withMessageContaining(WRITE_TOOL);
            verifyApprovalRuleManagement(client);
            assertThat(publishWriteTool(catalog)).isEqualTo(1);
            bindWriteToAgent(catalog, application.getBean(PgExtensionCatalog.class));
            assertThat(catalog.activeRevision(SELF_SERVICE).orElseThrow().catalog().tools())
                    .extracting(tool -> tool.definition().name()).containsExactly(WRITE_TOOL);

            var protectedRule = RULES + "/certificate";
            var rejected = client.delete(protectedRule, CONFIGURED_ADMIN, 409);
            assertThat(rejected.at("/detail/missingApprovalCoverage").toString()).contains(WRITE_TOOL, SELF_SERVICE);
            assertThat(client.get(protectedRule, CONFIGURED_ADMIN, 200).path("enabled").asBoolean()).isTrue();
            assertThat(client.delete(GROUPS + "/certificates/members/RL000007", CONFIGURED_ADMIN, 409)
                    .at("/detail/missingApprovalCoverage").toString()).contains(WRITE_TOOL, SELF_SERVICE);

            var jdbc = JdbcClient.create(application.getBean(javax.sql.DataSource.class));
            assertThat(jdbc.sql("""
                    SELECT action FROM audit_logs WHERE actor_rlzy_id = :actor
                      AND target_id IN ('certificate', 'certificates') ORDER BY id
                    """).param("actor", CONFIGURED_ADMIN).query(String.class).list())
                    .containsExactly("CREATE", "SAVE_MEMBER", "UPDATE", "CREATE", "UPDATE");
        }
    }

    @Test
    @Timeout(100)
    void approvalsResumeThePinnedTurnAndKeepDeniedOrRejectedWritesOutOfHrms() throws Exception {
        try (var resources = new Infrastructure(); var gateway = new MockOpenAiGateway(ServerIntegrationTest::approvalChat);
             var application = SpringApplication.run(AstraServerApplication.class, resources.arguments(gateway.url()))) {
            var client = new Api(((ServletWebServerApplicationContext) application).getWebServer().getPort());
            var db = JdbcClient.create(application.getBean(javax.sql.DataSource.class));

            var leave = submit(client, ADMIN, "批准请假");
            assertThat(leave.stream().lines().toString()).contains("parked");
            assertParkedAndReleased(db, leave.key());
            assertThat(receipts(db)).isZero();
            verifyApprovedLeave(client, application, leave);
            assertThat(receipts(db)).isEqualTo(1);
            assertThat(db.sql("""
                    SELECT COUNT(*) FROM mock_hrms_write_receipts w JOIN events e
                      ON e.data ->> 'effectId' = w.effect_id
                    WHERE e.session_key = :key AND e.type = 'effect/intent' AND w.operation = 'LEAVE_APPLY'
                    """).param("key", leave.key()).query(Long.class).single()).isEqualTo(1);
            assertThat(db.sql("""
                    SELECT data ->> 'agentRevision' FROM events
                    WHERE session_key = :key AND type = 'turn/start' AND data ->> 'trigger' = 'approval-resume'
                    """).param("key", leave.key()).query(String.class).single()).isEqualTo("1");

            var contact = submit(client, EMPLOYEE, "拒绝改电话");
            assertThat(contact.stream().lines().toString()).contains("parked");
            var pending = client.get(APPROVALS, ADMIN, 200).get(0);
            assertThat(pending.path("summary").asText()).contains("联系电话").doesNotContain(PHONE);
            assertThat(pending.toString()).doesNotContain(PHONE, "argsPreview");
            String answerPath = APPROVALS + "/" + pending.path("decisionId").asText() + "/answer";
            try (var stream = client.stream(contact.path(), contact.lastSeq(), null, EMPLOYEE)) {
                var first = client.postStatus(answerPath, ADMIN, answer(false, 1));
                var second = client.postStatus(answerPath, HRBP, answer(false, 1));
                assertThat(List.of(first.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS),
                        second.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS))).containsExactlyInAnyOrder(200, 409);
                assertThat(read(stream, lines -> contains(lines, "turn/end")).lines().toString()).contains("申请被拒绝");
            }
            assertThat(receipts(db)).isEqualTo(1);
            assertThat(client.get(APPROVALS + "?status=COMPLETED", ADMIN, 200).toString())
                    .contains("REJECTED", "CONSUMED").doesNotContain(PHONE);
            assertThat(client.get("/api/v1/me", ADMIN, 200).path("pendingApprovals").asInt()).isZero();

            var denied = submit(client, EMPLOYEE, "越权申请");
            assertThat(denied.stream().lines().toString()).contains("E_DATA_SCOPE").doesNotContain("parked", "effect/intent");
            assertThat(client.get(APPROVALS, ADMIN, 200)).isEmpty();
            assertThat(receipts(db)).isEqualTo(1);
        }
    }

    private static void verifyApprovedLeave(Api client, ApplicationContext application, Submitted leave) throws Exception {
        var pending = client.get(APPROVALS, HRBP, 200).get(0);
        assertThat(pending.path("summary").asText()).contains("请假", "2026-12-15");
        assertThat(pending.path("pinnedAgentRevision").asInt()).isEqualTo(1);
        assertThat(client.get("/api/v1/me", HRBP, 200).path("pendingApprovals").asInt()).isEqualTo(1);
        assertThat(client.get("/api/v1/me", ADMIN, 200).path("pendingApprovals").asInt()).isZero();
        assertThat(client.get(APPROVALS, EMPLOYEE, 200)).isEmpty();

        String path = APPROVALS + "/" + pending.path("decisionId").asText() + "/answer";
        client.post(path, EMPLOYEE, answer(true, 1), 403);
        client.post(path, ADMIN, answer(true, 1), 403);
        client.post(path, ADMIN, answer(false, 1), 403);
        client.post(path, HRBP, answer(true, 2), 409);

        String members = GROUPS + "/mock-hr-approvers/members";
        client.delete(members + "/" + HRBP, ADMIN, 204);
        assertThat(client.get(APPROVALS, HRBP, 200)).isEmpty();
        client.post(path, HRBP, answer(true, 1), 403);
        client.post(members, ADMIN, JSON.createObjectNode().put("rlzy_id", HRBP).toString(), 200);

        publishNextRevision(application);
        try (var stream = client.stream(leave.path(), leave.lastSeq(), null, ADMIN)) {
            assertThat(client.post(path, HRBP, answer(true, 1), 200).path("revision").asInt()).isEqualTo(2);
            assertThat(read(stream, lines -> contains(lines, "turn/end")).lines().toString())
                    .contains("approval-resume", "receipt_id");
        }
        client.post(path, HRBP, answer(true, 1), 409);
    }

    private static void publishNextRevision(ApplicationContext application) {
        var store = application.getBean(PgExtensionCatalog.class);
        var catalog = application.getBean(HrExtensionCatalog.class);
        var header = store.enabledAgents().stream().filter(agent -> SELF_SERVICE.equals(agent.agentId()))
                .findFirst().orElseThrow();
        var current = store.activeAgent(SELF_SERVICE).orElseThrow().spec();
        var draft = new HrExtensionCatalog.AgentDraft(header, current.model(), "审批挂起期间发布的新角色",
                List.of("hr_contact_update", "hr_leave_apply"), List.of());
        assertThat(catalog.publishAgent(draft, new Publication(ADMIN, "验证回合锁定"))).isEqualTo(2);
    }

    private static Submitted submit(Api client, String actor, String text) throws Exception {
        String payload = JSON.createObjectNode().put("agentId", SELF_SERVICE).toString();
        String key = client.post("/api/v1/sessions", actor, payload, 201)
                .path("sessionKey").asText();
        String path = "/api/v1/sessions/" + key;
        try (var stream = client.stream(path, 0, null, actor)) {
            String message = JSON.createObjectNode().put("text", text).put("clientId", "web").put("commandId", "first-" + key)
                    .toString();
            client.post(path + "/messages", actor, message, 202);
            return new Submitted(key, path, read(stream, lines -> contains(lines, "turn/end")));
        }
    }

    private static void assertParkedAndReleased(JdbcClient db, String key) throws InterruptedException {
        var query = db.sql("""
                SELECT s.run_state = 'PARKED' AND l.expires_at <= CLOCK_TIMESTAMP()
                FROM sessions s JOIN writer_leases l USING (session_key) WHERE s.session_key = :key
                """).param("key", key);
        for (int attempt = 0; attempt < 100; attempt++) {
            if (query.query(Boolean.class).single()) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("PARKED 后仍未释放写租约");
    }

    private static long receipts(JdbcClient db) {
        return db.sql("SELECT COUNT(*) FROM mock_hrms_write_receipts").query(Long.class).single();
    }

    private static String answer(boolean approve, int revision) {
        return JSON.createObjectNode().put("approve", approve).put("expectedRevision", revision).toString();
    }

    private static List<JsonNode> approvalChat(JsonNode request) {
        var messages = request.path("messages");
        var last = messages.get(messages.size() - 1);
        if ("tool".equals(last.path("role").asText())) {
            return MockOpenAiGateway.reply("已收到处理结果。");
        }
        return switch (last.path("content").asText()) {
            case "批准请假" -> MockOpenAiGateway.propose("hr_leave_apply", """
                    {"leave_type":"ANNUAL","start_date":"2026-12-15","end_date":"2026-12-16","reason":"私人安排"}
                    """);
            case "拒绝改电话" -> MockOpenAiGateway.propose("hr_contact_update", JSON.createObjectNode().put("phone", PHONE).toString());
            case "越权申请" -> MockOpenAiGateway.propose("hr_leave_apply", """
                    {"leave_type":"ANNUAL","start_date":"2026-12-15","end_date":"2026-12-16","target_rlzy_id":"RL000008"}
                    """);
            default -> throw new IllegalArgumentException("未知模拟请求");
        };
    }

    private record Submitted(String key, String path, StreamResult stream) {
        long lastSeq() {
            return stream.ids().get(stream.ids().size() - 1);
        }
    }

    private static void verifyApprovalGroupManagement(Api client) throws Exception {
        assertThat(client.get(GROUPS, null, 401).path("code").asText()).isEqualTo("E_FORBIDDEN");
        client.get(GROUPS + "/member-candidates?query=RL000007", EMPLOYEE, 403);
        client.get(RULES, "RL000007", 403);
        client.post(GROUPS, EMPLOYEE, "{", 403);
        assertThat(client.get(GROUPS + "/mock-hr-approvers/members", CONFIGURED_ADMIN, 200)).hasSize(2);
        var candidates = client.get(GROUPS + "/member-candidates?query=RL000007", CONFIGURED_ADMIN, 200);
        assertThat(candidates.get(0).path("rlzy_id").asText()).isEqualTo("RL000007");
        assertThat(candidates.get(0).path("name").asText()).isNotBlank();
        assertThat(candidates.toString()).doesNotContain("phone", "identity_number", "job_title");

        client.post(GROUPS, CONFIGURED_ADMIN, """
                {"groupId":"certificates","name":"证明审批"}
                """, 201);
        client.post(GROUPS + "/certificates/members", CONFIGURED_ADMIN, """
                {"rlzy_id":"unrecognized"}
                """, 400);
        var member = client.post(GROUPS + "/certificates/members", CONFIGURED_ADMIN, """
                {"rlzy_id":"RL000007","name":"请求伪造姓名","deptName":"请求伪造部门"}
                """, 200);
        assertThat(member.path("rlzy_id").asText()).isEqualTo("RL000007");
        assertThat(member.path("name").asText()).isEqualTo(candidates.get(0).path("name").asText());
        assertThat(member.path("deptName").asText()).isEqualTo(candidates.get(0).path("deptName").asText());
        client.put(GROUPS + "/certificates", CONFIGURED_ADMIN, """
                {"name":"人事证明审批组","enabled":true}
                """, 200);
    }

    private static void verifyApprovalRuleManagement(Api client) throws Exception {
        String newRule = """
                {"ruleId":"certificate","groupId":"certificates","toolName":"ext_hr_certificate_apply",
                 "agentId":"hr-self-service"}
                """;
        client.post(RULES, EMPLOYEE, newRule, 403);
        var rule = client.post(RULES, CONFIGURED_ADMIN, newRule, 201);
        assertThat(rule.path("expiresInHours").asInt()).isEqualTo(24);
        assertThat(rule.path("forbidSelfApproval").asBoolean()).isTrue();
        assertThat(rule.path("priority").asInt()).isEqualTo(100);
        client.put(RULES + "/certificate", CONFIGURED_ADMIN, """
                {"groupId":"certificates","expiresInHours":0}
                """, 400);
        client.put(RULES + "/certificate", CONFIGURED_ADMIN, """
                {"groupId":"certificates","expiresInHours":36,"toolName":"ext_hr_certificate_apply",
                 "agentId":"hr-self-service"}
                """, 200);
    }

    private static int publishWriteTool(HrExtensionCatalog catalog) {
        var schema = new ToolSchema(WRITE_TOOL, "申请开具在职证明", JSON.createObjectNode().put("type", "object"));
        var meta = new ToolMeta(false, false, true, ReplayPolicy.IDEMPOTENT, Sensitivity.L2, Set.of(), Set.of(),
                DeferLoading.AUTO, ToolMeta.DEFAULT_INVALID_ARGUMENT_LIMIT);
        var http = new HttpToolSpec("POST", "/internal/certificate/apply", Map.of(), null, "$", Map.of(), "在职证明申请");
        return catalog.publishHttpTool(schema.description(), schema, meta, http, new Publication(ADMIN, "审批配置测试"));
    }

    private static void bindWriteToAgent(HrExtensionCatalog catalog, PgExtensionCatalog extensions) {
        var agent = extensions.enabledAgents().stream().filter(header -> SELF_SERVICE.equals(header.agentId()))
                .findFirst().orElseThrow();
        var active = extensions.activeAgent(SELF_SERVICE).orElseThrow().spec();
        var draft = new HrExtensionCatalog.AgentDraft(agent, active.model(), active.persona(), List.of(WRITE_TOOL), List.of());
        catalog.publishAgent(draft, new Publication(ADMIN, "绑定外部写工具"));
    }

    private static void verifyIdentity(Api client) throws Exception {
        assertThat(client.get("/api/v1/me", null, 401).path("code").asText()).isEqualTo("E_FORBIDDEN");
        assertThat(client.get("/api/v1/me?rlzy_id=" + EMPLOYEE, "UNKNOWN", 401).path("traceId").asText()).isNotBlank();
        var profile = client.get("/api/v1/me?rlzy_id=" + ADMIN, EMPLOYEE, 200);
        assertThat(profile.path("rlzy_id").asText()).isEqualTo(EMPLOYEE);
        assertThat(profile.path("dataScope").asText()).isEqualTo("SELF");
        assertThat(profile.path("agents").get(0).path("activeRevision").asInt()).isEqualTo(1);
        assertThat(profile.path("devSwitcher").path("identities")).hasSize(35);
        assertThat(client.get("/api/v1/me?rlzy_id=" + ADMIN, null, 200).path("agents")).hasSize(3);
        var configuredAdmin = client.get("/api/v1/me", "RL000010", 200);
        assertThat(configuredAdmin.path("roles").toString()).contains("ADMIN", "EMPLOYEE");
        assertThat(configuredAdmin.path("dataScope").asText()).isEqualTo("ALL");
    }

    private static StreamResult runConversation(Api client, String session) throws Exception {
        try (var stream = client.stream(session, 0, null)) {
            String command = """
                    {"text":"查年假制度、我的档案和十一月工资条","kind":"PROMPT","clientId":"web","commandId":"first"}
                    """;
            assertThat(client.post(session + "/messages", EMPLOYEE, command, 202).path("accepted").asBoolean()).isTrue();
            assertThat(client.post(session + "/messages", EMPLOYEE, command, 202).path("accepted").asBoolean()).isFalse();
            return read(stream, lines -> contains(lines, "turn/end") && contains(lines, "text_delta"));
        }
    }

    private static void verifyDetailsAndTrace(Api client, String session) throws Exception {
        var timeline = client.get(session + "/timeline", EMPLOYEE, 200);
        long seq = 0;
        for (var entry : timeline.path("entries")) {
            if ("secureCard".equals(entry.path("kind").asText())) {
                seq = entry.at("/position/seq").asLong();
            }
        }
        assertThat(seq).isPositive();
        assertThat(timeline.toString()).doesNotContain("gross_pay", "net_pay");
        var details = client.get(session + "/details/" + seq, EMPLOYEE, 200);
        assertThat(details.at("/uiDetails/rlzy_id").asText()).isEqualTo(EMPLOYEE);
        assertThat(details.at("/uiDetails/net_pay").decimalValue()).isPositive();
        assertThat(client.get(session + "/details/" + seq, ADMIN, 403).toString())
                .doesNotContain("gross_pay", "net_pay", details.at("/uiDetails/net_pay").asText());
        var trace = client.get(session + "/trace", EMPLOYEE, 200);
        assertThat(trace.path("integrityStatus").asText()).isEqualTo("VERIFIED");
        assertThat(trace.toString()).contains("promptSections", "toolSchemas", "core.safety", "hr_payslip")
                .doesNotContain("gross_pay", "net_pay");
        var requests = new ArrayList<JsonNode>();
        trace.path("entries").forEach(entry -> {
            if (entry.path("request").isObject()) {
                requests.add(entry.path("request"));
            }
        });
        assertThat(requests).hasSize(2).allSatisfy(request -> {
            assertThat(request.path("agentRevision").asInt()).isEqualTo(1);
            assertThat(request.at("/promptSections/0/text").asText()).isNotBlank();
            assertThat(request.path("toolSchemas")).isNotEmpty();
        });
    }

    private static void verifyReplayAndCancellation(Api client, String session, StreamResult first,
                                                     MockOpenAiGateway gateway) throws Exception {
        long finalSeq = first.ids().get(first.ids().size() - 1);
        try (var replay = client.stream(session, 0, finalSeq - 1)) {
            var caughtUp = read(replay, lines -> contains(lines, "id:" + finalSeq));
            assertThat(caughtUp.ids()).containsExactly(finalSeq);
        }
        try (var second = client.stream(session, finalSeq, null)) {
            client.post(session + "/messages", EMPLOYEE, """
                    {"text":"再核对一次","clientId":"web","commandId":"second"}
                    """, 202);
            assertThat(gateway.cancellationTurnStarted.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isTrue();
            assertThat(client.post(session + "/cancel", EMPLOYEE, null, 202).path("requested").asBoolean()).isTrue();
            gateway.allowCancellationTurnResponse.countDown();
            var cancelled = read(second, lines -> contains(lines, "turn/end"));
            assertThat(cancelled.lines().toString()).contains("cancelled").doesNotContain("text_delta");
            assertThat(cancelled.ids()).allSatisfy(seq -> assertThat(seq).isGreaterThan(finalSeq));
        }
    }

    private static boolean contains(List<String> lines, String value) {
        return lines.stream().anyMatch(line -> line.contains(value));
    }

    private static StreamResult read(InputStream stream, Predicate<List<String>> complete) throws Exception {
        return CompletableFuture.supplyAsync(() -> {
            var reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
            var lines = new ArrayList<String>();
            var ids = new ArrayList<Long>();
            try {
                for (String line; (line = reader.readLine()) != null; ) {
                    lines.add(line);
                    if (line.startsWith("id:")) {
                        ids.add(Long.parseLong(line.substring(3).strip()));
                    }
                    if (line.isEmpty() && complete.test(lines)) {
                        return new StreamResult(List.copyOf(lines), List.copyOf(ids));
                    }
                }
                throw new AssertionError("SSE 提前结束 " + lines);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }).get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
    }

    private record StreamResult(List<String> lines, List<Long> ids) {
    }

    private static final class Api {
        private final HttpClient transport = HttpClient.newHttpClient();
        private final String base;

        private Api(int port) {
            base = "http://127.0.0.1:" + port;
        }

        JsonNode get(String path, String rlzyId, int status) throws Exception {
            return json(request(path, rlzyId).GET(), status);
        }

        JsonNode post(String path, String rlzyId, String data, int status) throws Exception {
            var builder = request(path, rlzyId);
            if (data == null) {
                return json(builder.POST(HttpRequest.BodyPublishers.noBody()), status);
            }
            return json(builder.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(data)), status);
        }

        CompletableFuture<Integer> postStatus(String path, String rlzyId, String data) {
            var request = request(path, rlzyId).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(data)).build();
            return transport.sendAsync(request, HttpResponse.BodyHandlers.discarding()).thenApply(HttpResponse::statusCode);
        }

        JsonNode put(String path, String rlzyId, String data, int status) throws Exception {
            return json(request(path, rlzyId).header("Content-Type", "application/json")
                    .PUT(HttpRequest.BodyPublishers.ofString(data)), status);
        }

        JsonNode delete(String path, String rlzyId, int status) throws Exception {
            return json(request(path, rlzyId).DELETE(), status);
        }

        InputStream stream(String session, long after, Long previous) throws Exception {
            return stream(session, after, previous, EMPLOYEE);
        }

        InputStream stream(String session, long after, Long previous, String rlzyId) throws Exception {
            var builder = request(session + "/stream?rlzy_id=" + rlzyId + "&after=" + after, null)
                    .header("Accept", "text/event-stream");
            if (previous != null) {
                builder.header("Last-Event-ID", previous.toString());
            }
            var response = transport.send(builder.GET().build(), HttpResponse.BodyHandlers.ofInputStream());
            assertThat(response.statusCode()).isEqualTo(200);
            return response.body();
        }

        private HttpRequest.Builder request(String path, String rlzyId) {
            var builder = HttpRequest.newBuilder(URI.create(base + path)).timeout(TIMEOUT);
            return rlzyId == null ? builder : builder.header("X-Rlzy-Id", rlzyId);
        }

        private JsonNode json(HttpRequest.Builder request, int status) throws Exception {
            var response = transport.send(request.build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).as("HTTP %s %s", response.uri().getPath(), response.body()).isEqualTo(status);
            return JSON.readTree(response.body());
        }
    }

    private static final class Infrastructure implements AutoCloseable {
        private final String id = "astra_server_it_" + UUID.randomUUID().toString().replace("-", "");
        private final String pgUrl = System.getenv().getOrDefault("ASTRA_PG_IT_URL", "jdbc:postgresql://localhost:5432/hrms_astra");
        private final String pgUsername = System.getenv().getOrDefault("ASTRA_PG_IT_USER", "astra");
        private final String pgPassword = System.getenv().getOrDefault("ASTRA_PG_IT_PASSWORD", "astra_secret");
        private final String esUrl = System.getenv().getOrDefault("ASTRA_ES7_IT_URL", "http://localhost:9200");

        String[] arguments(String gateway) {
            String separator = pgUrl.contains("?") ? "&" : "?";
            return new String[] {"--server.port=0", "--server.shutdown=immediate",
                    "--spring.datasource.url=" + pgUrl + separator + "currentSchema=" + id,
                    "--spring.datasource.username=" + pgUsername, "--spring.datasource.password=" + pgPassword,
                    "--spring.flyway.schemas=" + id, "--spring.flyway.default-schema=" + id,
                    "--spring.ai.openai.base-url=" + gateway, "--spring.ai.openai.api-key=fixture",
                    "--spring.ai.openai.chat.options.model=fixture-model", "--astra.es7.uris=" + esUrl,
                    "--astra.es7.index-alias=" + id, "--astra.es7.embedding-dims=2",
                    "--astra.identity.admin-rlzy-ids=RL000001,RL000010", "--astra.identity.dev-switcher-enabled=true"};
        }

        @Override
        public void close() {
            try {
                RestClient.create(esUrl).delete().uri("/{index}", id + "_v1").retrieve().toBodilessEntity();
            } catch (HttpClientErrorException.NotFound absent) {
                // 启动前失败时可能还没有创建隔离索引。
            } finally {
                var source = new PGSimpleDataSource();
                source.setUrl(pgUrl);
                source.setUser(pgUsername);
                source.setPassword(pgPassword);
                Flyway.configure().dataSource(source).schemas(id).defaultSchema(id)
                        .cleanDisabled(false).load().clean();
            }
        }
    }
}
