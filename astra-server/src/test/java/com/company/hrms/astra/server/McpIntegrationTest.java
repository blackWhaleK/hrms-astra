package com.company.hrms.astra.server;

import com.company.hrms.astra.server.ServerIntegrationTest.Api;
import com.company.hrms.astra.server.ServerIntegrationTest.Infrastructure;
import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.jdbc.core.simple.JdbcClient;

import javax.sql.DataSource;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static com.company.hrms.astra.server.AdminCatalogIntegrationTest.publication;
import static com.company.hrms.astra.server.AdminCatalogIntegrationTest.tool;
import static com.company.hrms.astra.server.ServerIntegrationTest.api;
import static org.assertj.core.api.Assertions.assertThat;

class McpIntegrationTest {
    static final String ADMIN = "RL000001";
    static final String EMPLOYEE = "RL000009";
    static final String SELF = "hr-self-service";
    static final String RECRUIT = "recruit-talent";
    static final String RESUMES = "recruit_recent_resumes";
    static final String LIST = """
            {"jsonrpc":"2.0","method":"tools/list","id":"list"}
            """;

    @Test
    void negotiatesStatelessHttpAndEnforcesDynamicRolesScopeAndConfidentiality() throws Exception {
        try (var resources = new Infrastructure(); var gateway = new MockOpenAiGateway();
             var app = SpringApplication.run(AstraServerApplication.class, resources.arguments(gateway.url()))) {
            var client = api(app);
            assertThat(client.rpc("/mcp", null, LIST, 401).path("code").asText()).isEqualTo("E_FORBIDDEN");
            client.rpc("/mcp/extra", "unknown", LIST, 401);
            client.rpc("/mcp?rlzy_id=" + ADMIN, "unknown", LIST, 401);
            client.rpc("/mcp/" + SELF, null, LIST, 401);
            for (String path : List.of("/mcp", "/mcp/a/b", "/mcp/unknown")) {
                client.rpc(path, ADMIN, LIST, 404);
            }
            client.rpc("/mcp/unregistered", ADMIN, """
                    {"jsonrpc":"2.0","method":"tools/call","id":3,"params":{"name":"hr_my_profile","arguments":{}}}
                    """, 404);
            assertThat(client.get("/api/v1/admin/mcp/audits", ADMIN, 200)).isEmpty();
            var initialized = client.rpc("/mcp/" + SELF + "?rlzy_id=" + EMPLOYEE, null, """
                    {"jsonrpc":"2.0","method":"initialize","id":1,"params":{"protocolVersion":"2025-03-26",
                    "capabilities":{},"clientInfo":{"name":"test","version":"1"}}}
                    """, 200);
            assertThat(initialized.at("/result/serverInfo/name").asText()).isEqualTo("hrms-astra");
            assertThat(initialized.at("/result/serverInfo/version").asText()).isEqualTo("1.6.0");
            assertThat(initialized.at("/result/capabilities/tools").isObject()).isTrue();
            client.rpc("/mcp/" + SELF, EMPLOYEE, """
                    {"jsonrpc":"2.0","method":"notifications/initialized"}
                    """, 202);
            assertThat(client.rpc("/mcp/" + SELF, ADMIN, """
                    {"jsonrpc":"2.0","id":2,"method":"ping"}
                    """, 200).path("result").isObject()).isTrue();
            assertThat(list(client, EMPLOYEE)).isEmpty();
            rejected(client, "hr_my_profile", "{}", "E_FORBIDDEN");
            expose(client, SELF, true);
            assertThat(list(client, EMPLOYEE).toString()).contains("hr_my_profile", "additionalProperties",
                    "hr_payslip", "pay_month").doesNotContain("hr_employee_profile");
            assertThat(list(client, ADMIN).toString()).doesNotContain("hr_employee_profile");
            rejected(client, "hr_employee_profile", "{}", "E_FORBIDDEN");
            rejected(client, "hr_leave_balance", "{\"target_rlzy_id\":\"RL000001\"}", "E_DATA_SCOPE");
            rejected(client, "hr_payslip", "{\"pay_month\":\"invalid\"}", "E_RELATION");
            var payroll = call(client, EMPLOYEE, "hr_payslip", "{}");
            assertThat(payroll.path("isError").asBoolean()).isFalse();
            assertThat(text(payroll)).contains("工作台").doesNotContainPattern("[0-9]").doesNotContain("net_pay", "gross_pay");
            assertThat(text(call(client, EMPLOYEE, "hr_my_profile", "null"))).contains("****", EMPLOYEE);
            client.post("/api/v1/admin/plugins/hrms.profile/toggle", ADMIN, "{\"enabled\":false}", 200);
            assertThat(list(client, ADMIN).toString()).doesNotContain("hr_my_profile");
            rejected(client, "hr_my_profile", "{}", "E_FORBIDDEN");
            expose(client, SELF, false);
            rejected(client, "hr_payslip", "{}", "E_FORBIDDEN");
            assertThat(client.get("/api/v1/admin/mcp/audits", ADMIN, 200)).hasSize(8);
            assertThat(client.get("/api/v1/admin/mcp/audits?outcome=SUCCESS", ADMIN, 200)).hasSize(2);
            var jdbc = JdbcClient.create(app.getBean(DataSource.class));
            assertThat(jdbc.sql("SELECT COUNT(*) FROM sessions").query(Integer.class).single()).isZero();
            assertThat(jdbc.sql("SELECT COUNT(DISTINCT trace_id) FROM mcp_call_audits").query(Integer.class).single())
                    .isEqualTo(8);
        }
    }

    @Test
    void isolatesSceneMembershipAndRecruitmentDepartments() throws Exception {
        try (var resources = new Infrastructure(); var gateway = new MockOpenAiGateway();
             var app = SpringApplication.run(AstraServerApplication.class, resources.arguments(gateway.url()))) {
            var client = api(app);
            expose(client, SELF, true);
            expose(client, RECRUIT, true);
            assertThat(list(client, ADMIN).toString()).contains("hr_my_profile").doesNotContain(RESUMES);
            assertThat(list(client, ADMIN, RECRUIT)).extracting(tool -> tool.path("name").asText()).containsExactly(RESUMES);
            assertThat(text(call(client, ADMIN, RESUMES, "{}"))).isEqualTo("E_FORBIDDEN");
            assertThat(text(call(client, ADMIN, RECRUIT, "hr_my_profile", "{}"))).isEqualTo("E_FORBIDDEN");
            assertThat(list(client, EMPLOYEE, RECRUIT)).isEmpty();
            assertThat(text(call(client, EMPLOYEE, RECRUIT, RESUMES, "{}"))).isEqualTo("E_FORBIDDEN");
            // 经理场景包含所有员工均可调用的本人资料，单独验证场景角色边界。
            String manager = "hr-manager-copilot";
            expose(client, manager, true);
            assertThat(list(client, EMPLOYEE, manager)).isEmpty();
            assertThat(text(call(client, EMPLOYEE, manager, "hr_my_profile", "{}"))).isEqualTo("E_FORBIDDEN");
            var resumes = text(call(client, "RL000007", RECRUIT, RESUMES, "{}"));
            assertThat(resumes).contains("D02", "D03", "138****5678")
                    .doesNotContain("D01", "D04", "D05", "D06", "R007").doesNotContainPattern("[0-9]{11}");
            assertThat(text(call(client, "RL000004", RECRUIT, RESUMES, "{}")))
                    .contains("D04", "138****1004").doesNotContain("D02", "D03");
            assertThat(client.get("/api/v1/admin/mcp/audits?agentId=" + RECRUIT, ADMIN, 200))
                    .hasSize(4).allMatch(row -> RECRUIT.equals(row.path("agentId").asText()));
            var db = JdbcClient.create(app.getBean(DataSource.class));
            assertThat(db.sql("SELECT COUNT(*) FROM sessions").query(Integer.class).single()).isZero();
        }
    }

    @Test
    void endpointAndIdentityFilterMoveTogetherAndSwitchOffWithoutAnAlternateRoute() throws Exception {
        try (var resources = new Infrastructure(); var gateway = new MockOpenAiGateway()) {
            var args = new ArrayList<>(List.of(resources.arguments(gateway.url())));
            args.add("--astra.mcp.endpoint=/internal/tools");
            try (var app = SpringApplication.run(AstraServerApplication.class, args.toArray(String[]::new))) {
                var client = api(app);
                client.rpc("/internal/tools", null, LIST, 401);
                client.rpc("/internal/tools", ADMIN, LIST, 404);
                client.rpc("/internal/tools/" + SELF, ADMIN, LIST, 200);
                assertThat(client.get("/api/v1/admin/mcp/scenes", ADMIN, 200))
                        .allMatch(row -> row.path("endpointPath").asText().equals("/internal/tools/" + row.path("agentId").asText()));
                client.rpc("/mcp", ADMIN, LIST, 404);
            }
            args.add("--spring.ai.mcp.server.enabled=false");
            try (var app = SpringApplication.run(AstraServerApplication.class, args.toArray(String[]::new))) {
                var client = api(app);
                client.rpc("/internal/tools/" + SELF, null, LIST, 404);
                client.rpc("/internal/tools/" + SELF, ADMIN, LIST, 404);
                client.rpc("/internal/tools", null, LIST, 404);
            }
            args.remove("--spring.ai.mcp.server.enabled=false");
            args.add("--astra.mcp.enabled=false");
            args.add("--spring.ai.mcp.server.enabled=true");
            try (var app = SpringApplication.run(AstraServerApplication.class, args.toArray(String[]::new))) {
                var client = api(app);
                client.rpc("/internal/tools", ADMIN, LIST, 404);
                client.rpc("/internal/tools", null, LIST, 404);
                client.rpc("/mcp", ADMIN, LIST, 404);
                client.rpc("/mcp", null, LIST, 404);
                client.rpc("/internal/tools/" + SELF, null, LIST, 404);
                client.rpc("/internal/tools/" + SELF, ADMIN, LIST, 404);
                client.rpc("/api/v1/admin/mcp/scenes", null, LIST, 401);
            }
        }
    }

    @Test
    void publishesHttpToolWithoutRestartAndTruncatesMaskedMultibyteResult() throws Exception {
        var upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/internal/api/status", request -> {
            var body = """
                    {"payload":{"phone":"13600009999","body":"%s"}}
                    """.formatted("资料".repeat(8000)).getBytes(StandardCharsets.UTF_8);
            request.sendResponseHeaders(200, body.length);
            try (var response = request.getResponseBody()) {
                response.write(body);
            }
        });
        upstream.start();
        try (var resources = new Infrastructure(); var gateway = new MockOpenAiGateway()) {
            var args = new ArrayList<>(List.of(resources.arguments(gateway.url())));
            args.add("--astra.hrms.base-url=http://127.0.0.1:" + upstream.getAddress().getPort());
            args.add("--astra.hrms.allowed-hosts=127.0.0.1");
            try (var app = SpringApplication.run(AstraServerApplication.class, args.toArray(String[]::new))) {
                var client = api(app);
                var tools = "/api/v1/admin/declarative-tools";
                var name = "ext_hr_lookup";
                assertThat(list(client, ADMIN)).isEmpty();
                var draft = client.post(tools, ADMIN, tool(name, "/internal/api/status", true), 201);
                var path = tools + "/" + name;
                var current = client.post(path + "/publish", ADMIN, publication(draft), 200);
                expose(client, SELF, true);
                assertThat(list(client, ADMIN).toString()).doesNotContain(name);
                publishSelf(client, name);
                assertThat(list(client, ADMIN).toString()).contains(name);
                assertThat(list(client, EMPLOYEE)).isEmpty();
                rejected(client, name, "{}", "E_FORBIDDEN");
                // 仅发布底层 HTTP 新版本，不能替换当前场景已经冻结的执行体。
                var draftV2 = client.put(path + "/draft", ADMIN, """
                        {"expectedUpdatedAt":%s,"draft":%s}
                        """.formatted(current.get("updatedAt"), draft.get("draft").toString()
                                .replace("/internal/api/status", "/internal/api/new")), 200);
                client.post(path + "/publish", ADMIN, publication(draftV2), 200);
                var result = text(call(client, ADMIN, name, "{}"));
                assertThat(result).contains("136****9999", "[truncated]").doesNotContain("13600009999", "�");
                assertThat(result.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(32768);
            }
        } finally {
            upstream.stop(0);
        }
    }

    static void publishSelf(Api client, String name) throws Exception {
        String path = "/api/v1/admin/agents/" + SELF;
        var version = client.get(path, ADMIN, 200);
        var saved = client.put(path + "/draft", ADMIN, """
                {"expectedUpdatedAt":%s,"draft":{"persona":"场景版本测试","primaryModel":"test-model","maxSteps":8,
                 "streaming":false,"tools":["%s"],"skills":[]}}
                """.formatted(version.get("updatedAt"), name), 200);
        client.post(path + "/publish", ADMIN, publication(saved), 200);
    }

    static void expose(Api client, String agentId, boolean enabled) throws Exception {
        client.put("/api/v1/admin/mcp/scenes/" + agentId + "/exposure", ADMIN, "{\"enabled\":" + enabled + "}", 200);
    }

    static JsonNode list(Api client, String actor) throws Exception {
        return list(client, actor, SELF);
    }

    static JsonNode list(Api client, String actor, String agentId) throws Exception {
        var result = client.rpc("/mcp/" + agentId, actor, LIST, 200);
        assertThat(result.at("/result/tools").isArray()).as(result.toString()).isTrue();
        return result.at("/result/tools");
    }

    static JsonNode call(Api client, String actor, String name, String arguments) throws Exception {
        return call(client, actor, SELF, name, arguments);
    }

    static JsonNode call(Api client, String actor, String agentId, String name, String arguments) throws Exception {
        var response = client.rpc("/mcp/" + agentId, actor, """
                {"jsonrpc":"2.0","method":"tools/call","id":3,"params":{"name":"%s","arguments":%s}}
                """.formatted(name, arguments), 200);
        assertThat(response.path("result").has("isError")).as(response.toString()).isTrue();
        return response.path("result");
    }

    static void rejected(Api client, String name, String arguments, String code) throws Exception {
        var result = call(client, EMPLOYEE, name, arguments);
        assertThat(result.path("isError").asBoolean()).isTrue();
        assertThat(text(result)).isEqualTo(code);
    }

    static String text(JsonNode result) {
        return result.at("/content/0/text").asText();
    }
}
