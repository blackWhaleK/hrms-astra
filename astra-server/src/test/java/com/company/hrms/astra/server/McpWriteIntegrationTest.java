package com.company.hrms.astra.server;

import com.company.hrms.astra.server.ServerIntegrationTest.Api;
import com.company.hrms.astra.server.ServerIntegrationTest.Infrastructure;
import com.company.hrms.astra.server.runtime.SessionRunner;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.junit.jupiter.api.Timeout;
import org.springframework.jdbc.core.simple.JdbcClient;

import javax.sql.DataSource;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.company.hrms.astra.server.McpIntegrationTest.*;
import static com.company.hrms.astra.server.ReconciliationIntegrationTest.launch;
import static com.company.hrms.astra.server.ServerIntegrationTest.api;
import static org.assertj.core.api.Assertions.assertThat;

class McpWriteIntegrationTest {
    private static final String TOOL = "hr_leave_apply";
    private static final String POLL = "astra_approval_status_get";
    private static final String ARGS = """
            {"leave_type":"ANNUAL","start_date":"2026-12-15","end_date":"2026-12-16","reason":"private-value"}
            """;
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void parksWithoutConfigurationLockAndPollsOnlyMatchingOwnedIdentifiers() throws Exception {
        try (var resources = new Infrastructure(); var model = new MockOpenAiGateway();
             var app = launch(resources, model, "mcp-poll", false)) {
            var client = api(app);
            expose(client, SELF, true);
            var schema = list(client, EMPLOYEE).valueStream()
                    .filter(tool -> POLL.equals(tool.path("name").asText()))
                    .findFirst().orElseThrow().path("inputSchema");
            assertThat(schema.path("type").asText()).isEqualTo("object");
            assertThat(schema.has("oneOf")).isFalse();
            assertThat(schema.path("additionalProperties").asBoolean(true)).isFalse();
            for (String key : List.of("approvalId", "sessionKey")) {
                var field = schema.path("properties").path(key);
                assertThat(field.path("description").asText()).isNotBlank();
                assertThat(field.path("pattern").asText()).isNotBlank();
            }

            JsonNode pending;
            // 另一个连接持有后台配置锁时，员工仍能在独立事务内提交申请。
            try (var admin = app.getBean(DataSource.class).getConnection(); var statement = admin.createStatement()) {
                admin.setAutoCommit(false);
                try {
                    statement.execute("LOCK TABLE approval_groups IN SHARE ROW EXCLUSIVE MODE");
                    pending = submit(client);
                } finally {
                    admin.rollback();
                }
            }
            var both = JSON.createObjectNode().put("approvalId", pending.path("approvalId").asText())
                    .put("sessionKey", pending.path("sessionKey").asText());
            for (var query : List.of(both.deepCopy().without("sessionKey"), both.deepCopy().without("approvalId"), both)) {
                var response = call(client, EMPLOYEE, POLL, query.toString());
                assertThat(response.path("isError").asBoolean()).isFalse();
                assertThat(JSON.readTree(text(response))).isEqualTo(pending);
            }
            rejected(client, POLL, "{}", "E_RELATION");
            rejected(client, POLL, "{\"sessionKey\":\"bad key\"}", "E_RELATION");
            var other = submit(client);
            both.put("approvalId", other.path("approvalId").asText());
            rejected(client, POLL, both.toString(), "E_FORBIDDEN");
        }
    }

    @Test
    @Timeout(120)
    void pendingWriteResumesOnlyOnRedisPeerAndTimeoutUsesOriginalKey() throws Exception {
        try (var resources = new Infrastructure(); var model = new MockOpenAiGateway();
             var a = launch(resources, model, "mcp-a", true)) {
            var client = api(a);
            var db = JdbcClient.create(a.getBean(DataSource.class));
            rejected(client, TOOL, ARGS, "E_FORBIDDEN");
            expose(client, SELF, true);
            rejected(client, "hr_transfer_apply", "{}", "E_FORBIDDEN");
            String groups = "/api/v1/admin/approval-groups";
            client.post(groups, ADMIN, """
                    {"groupId":"scene-leave","name":"员工自助请假审批"}
                    """, 201);
            client.post(groups + "/scene-leave/members", ADMIN, """
                    {"rlzy_id":"RL000001"}
                    """, 200);
            var dept = client.get("/api/v1/me", EMPLOYEE, 200).path("deptId").asText();
            client.post("/api/v1/admin/approval-rules", ADMIN, """
                    {"ruleId":"scene-leave","agentId":"hr-self-service","requesterDeptId":"%s",
                     "toolName":"hr_leave_apply","groupId":"scene-leave"}
                    """.formatted(dept), 201);
            assertThat(list(client, EMPLOYEE).toString()).contains(POLL);
            rejected(client, TOOL, "{}", "E_RELATION");
            rejected(client, TOOL, ARGS.replace("}", ",\"target_rlzy_id\":\"RL000001\"}"), "E_DATA_SCOPE");
            assertThat(db.sql("SELECT COUNT(*) FROM sessions").query(Integer.class).single()).isZero();
            assertThat(db.sql("SELECT COUNT(*) FROM mcp_call_audits WHERE outcome='REJECTED' AND NOT read_only")
                    .query(Integer.class).single()).isEqualTo(4);

            var pending = submit(client);
            var path = "/api/v1/sessions/" + pending.path("sessionKey").asText();
            var summary = client.get(path, EMPLOYEE, 200);
            assertThat(summary.path("agentId").asText()).isEqualTo(SELF);
            assertThat(db.sql("SELECT group_id FROM decisions_index WHERE agent_id = 'hr-self-service'")
                    .query(String.class).single()).isEqualTo("scene-leave");
            assertThat(summary.path("loopId").asText()).isEqualTo("astra.mcp");
            assertThat(summary.path("title").asText()).startsWith("[MCP]");
            assertThat(summary.path("runState").asText()).isEqualTo("PARKED");
            assertThat(client.get("/api/v1/sessions", EMPLOYEE, 200)).isEmpty();
            client.post(path + "/messages", EMPLOYEE, "{}", 403);
            client.post(path + "/cancel", EMPLOYEE, "{}", 403);
            client.get(path + "/trace", ADMIN, 403);
            assertThat(client.get(path + "/trace", EMPLOYEE, 200).toString()).contains("VERIFIED", TOOL);
            assertThat(db.sql("SELECT COUNT(*) FROM events WHERE type='effect/intent'").query(Integer.class).single()).isZero();
            var audit = client.get("/api/v1/admin/mcp/audits?outcome=PARKED", ADMIN, 200).get(0);
            assertThat(audit.path("agentId").asText()).isEqualTo(SELF);
            assertThat(audit.get("sessionKey")).isEqualTo(pending.get("sessionKey"));
            assertThat(audit.get("decisionId")).isEqualTo(pending.get("approvalId"));
            expose(client, SELF, false);
            assertThat(list(client, EMPLOYEE).toString()).contains(POLL).doesNotContain(TOOL);
            assertThat(list(client, EMPLOYEE, RECRUIT)).isEmpty();
            assertThat(list(client, EMPLOYEE, "hr-manager-copilot")).isEmpty();
            assertThat(list(client, ADMIN)).isEmpty();
            for (var key : new String[]{"sessionKey", "approvalId"}) {
                var query = JSON.createObjectNode().put(key, pending.get(key).asText()).toString();
                assertThat(text(call(client, EMPLOYEE, RECRUIT, POLL, query))).isEqualTo("E_FORBIDDEN");
                assertThat(text(call(client, ADMIN, POLL, query))).isEqualTo("E_FORBIDDEN");
                assertThat(text(call(client, EMPLOYEE, POLL, query))).contains("PENDING_APPROVAL");
            }
            try (var b = launch(resources, model, "mcp-b", true)) {
                // 作答节点不能本地推进，副本扫描间隔长于用例，只有真实订阅唤醒可以完成。
                a.getBean(SessionRunner.class).stop();
                var gateway = b.getBean(FaultingWriteGateway.class);
                gateway.mode = FaultingWriteGateway.Mode.TIMEOUT_AFTER_COMMIT;
                answer(client, pending, true);
                var result = await(client, pending, "COMPLETED");
                assertThat(result.at("/receipt/receipt_id").asText()).isNotBlank();
                assertThat(gateway.writes).hasSize(1);
                assertThat(gateway.lookups).extracting(row -> row.effectId()).containsExactly(gateway.writes.get(0).effectId());
                assertThat(client.get(path, EMPLOYEE, 200).path("runState").asText()).isEqualTo("IDLE");
                assertThat(client.get(path + "/trace", EMPLOYEE, 200).toString()).contains("VERIFIED");
                assertThat(db.sql("SELECT holder_pod FROM writer_leases").query(String.class).single()).startsWith("mcp-b");
                assertNoModel(db, model);
            }
        }
    }

    @Test
    void rejectionAndUncertainReconciliationDoNotLeakOrRepeatWrites() throws Exception {
        try (var resources = new Infrastructure(); var model = new MockOpenAiGateway();
             var app = launch(resources, model, "mcp-unknown", false)) {
            var client = api(app);
            var db = JdbcClient.create(app.getBean(DataSource.class));
            var gateway = app.getBean(FaultingWriteGateway.class);
            expose(client, SELF, true);
            db.sql("ALTER TABLE mcp_call_audits ADD CONSTRAINT reject_park CHECK (outcome <> 'PARKED')").update();
            rejected(client, TOOL, ARGS, "E_SEAM_MISSING");
            assertThat(db.sql("SELECT COUNT(*) FROM sessions").query(Integer.class).single()).isZero();
            assertThat(db.sql("SELECT COUNT(*) FROM decisions_index").query(Integer.class).single()).isZero();
            db.sql("ALTER TABLE mcp_call_audits DROP CONSTRAINT reject_park").update();
            var refused = submit(client);
            answer(client, refused, false);
            await(client, refused, "REJECTED");
            assertThat(gateway.writes).isEmpty();

            gateway.mode = FaultingWriteGateway.Mode.LOST_BEFORE_COMMIT;
            var unknown = submit(client);
            answer(client, unknown, true);
            await(client, unknown, "UNCERTAIN_RECONCILIATION");
            rejected(client, TOOL, ARGS, "E_VERIFICATION_REQUIRED");
            assertThat(db.sql("SELECT COUNT(*) FROM sessions").query(Integer.class).single()).isEqualTo(2);
            var item = client.get("/api/v1/admin/reconcile", ADMIN, 200).get(0);
            client.post("/api/v1/admin/reconcile/" + item.path("decisionId").asText(), ADMIN, """
                    {"outcome":"CONFIRMED_NOT_CREATED","expectedRevision":1,"reason":"已核对"}
                    """, 200);
            assertThat(await(client, unknown, "FAILED").toString()).contains("CONFIRMED_NOT_CREATED");
            var expired = submit(client);
            ReconciliationIntegrationTest.markExpired(app, expired.path("sessionKey").asText(), expired.path("approvalId").asText());
            await(client, expired, "EXPIRED");
            assertThat(gateway.writes).hasSize(1);
            assertNoModel(db, model);
        }
    }

    @Test
    void freezesTheExactHttpRevisionEvenWhenRepublishedBeforeApproval() throws Exception {
        var requests = new CopyOnWriteArrayList<String>();
        var upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/", request -> {
            var headers = request.getRequestHeaders();
            requests.add(request.getRequestURI().getPath() + ":" + headers.getFirst("X-Rlzy-Id")
                    + ":" + headers.getFirst("Idempotency-Key"));
            String payload = request.getRequestURI().getPath().equals("/v1/apply")
                    ? """
                      {"receipt_id":"CERT-77","receiptId":"13600009999","status":"OK","phone":"13600009999","reason":"private-value"}
                      """
                    : """
                      {"receipt_id":"202612160001","receiptId":1876543210987654321,"status":"13600009999","reason":"private-value"}
                      """;
            var body = ("{\"payload\":" + payload + "}").getBytes(StandardCharsets.UTF_8);
            request.sendResponseHeaders(200, body.length);
            try (var response = request.getResponseBody()) {
                response.write(body);
            }
        });
        upstream.start();
        try (var resources = new Infrastructure(); var model = new MockOpenAiGateway()) {
            var args = new ArrayList<>(List.of(resources.arguments(model.url())));
            args.add("--astra.hrms.base-url=http://127.0.0.1:" + upstream.getAddress().getPort());
            args.add("--astra.hrms.allowed-hosts=127.0.0.1");
            try (var app = SpringApplication.run(AstraServerApplication.class, args.toArray(String[]::new))) {
                var client = api(app);
                String name = "ext_hr_certificate";
                var tools = "/api/v1/admin/declarative-tools";
                var path = tools + "/" + name;
                client.post("/api/v1/admin/approval-rules", ADMIN, """
                        {"ruleId":"certificate","groupId":"mock-hr-approvers","toolName":"ext_hr_certificate"}
                        """, 201);
                var spec = AdminCatalogIntegrationTest.tool(name, "/v1/apply", false)
                        .replace("ADMIN", "EMPLOYEE").replace("\"AUTO\"", "true");
                var draft = client.post(tools, ADMIN, spec, 201);
                var first = client.post(path + "/publish", ADMIN, AdminCatalogIntegrationTest.publication(draft), 200);
                publishSelf(client, name);
                expose(client, SELF, true);
                var pending = JSON.readTree(text(call(client, EMPLOYEE, name, "{}")));
                assertThat(pending.path("status").asText()).isEqualTo("PENDING_APPROVAL");
                var next = client.put(path + "/draft", ADMIN, """
                        {"expectedUpdatedAt":%s,"draft":%s}
                        """.formatted(first.get("updatedAt"), JSON.readTree(spec.replace("/v1/", "/v2/")).get("draft")), 200);
                client.post(path + "/publish", ADMIN, AdminCatalogIntegrationTest.publication(next), 200);
                publishSelf(client, name);
                assertThat(requests).isEmpty();
                answer(client, pending, true);
                var receipt = await(client, pending, "COMPLETED").path("receipt");
                assertThat(receipt.toString()).contains("CERT-77").doesNotContain("phone", "reason", "13600009999");
                assertThat(requests).singleElement().asString().matches("/v1/apply:RL000009:[a-f0-9]{64}");
                var second = JSON.readTree(text(call(client, EMPLOYEE, name, "{}")));
                answer(client, second, true);
                var numbers = await(client, second, "COMPLETED").path("receipt");
                assertThat(numbers).isEqualTo(JSON.readTree("""
                        {"receipt_id":"202612160001","receiptId":"1876543210987654321"}
                        """));
                assertNoModel(JdbcClient.create(app.getBean(DataSource.class)), model);
            }
        } finally {
            upstream.stop(0);
        }
    }

    private static void assertNoModel(JdbcClient db, MockOpenAiGateway model) {
        assertThat(model.chat).isEmpty();
        assertThat(db.sql("SELECT COUNT(*) FROM cost_daily").query(Integer.class).single()).isZero();
        assertThat(db.sql("SELECT COUNT(*) FROM events WHERE type='cost/ledger'").query(Integer.class).single()).isZero();
    }

    private static JsonNode submit(Api client) throws Exception {
        var response = call(client, EMPLOYEE, TOOL, ARGS);
        assertThat(response.path("isError").asBoolean()).as(response.toString()).isFalse();
        var pending = JSON.readTree(text(response));
        assertThat(pending.path("status").asText()).isEqualTo("PENDING_APPROVAL");
        assertThat(pending.path("agentId").asText()).isEqualTo(SELF);
        assertThat(pending.toString()).contains("approvalId", "sessionKey", TOOL, "summary", "/#/approvals", "expiresAt")
                .doesNotContain("private-value");
        return pending;
    }

    private static void answer(Api client, JsonNode pending, boolean approve) throws Exception {
        client.post("/api/v1/approvals/" + pending.path("approvalId").asText() + "/answer", ADMIN,
                "{\"expectedRevision\":1,\"approve\":" + approve + "}", 200);
    }

    private static JsonNode await(Api client, JsonNode pending, String status) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(12).toNanos();
        var query = JSON.createObjectNode().put("approvalId", pending.path("approvalId").asText()).toString();
        JsonNode response;
        do {
            response = call(client, EMPLOYEE, POLL, query);
            assertThat(text(response)).doesNotContain("private-value", "已核对");
            if (text(response).contains(status)) {
                return JSON.readTree(text(response));
            }
            Thread.sleep(100);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("未到达 " + status + "，最后状态 " + response);
    }
}
