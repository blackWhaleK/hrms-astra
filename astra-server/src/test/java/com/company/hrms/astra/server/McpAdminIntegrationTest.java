package com.company.hrms.astra.server;

import com.company.hrms.astra.server.ServerIntegrationTest.Infrastructure;
import com.company.hrms.astra.store.db.mapper.McpMapper;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.jdbc.core.simple.JdbcClient;

import javax.sql.DataSource;

import static com.company.hrms.astra.server.AdminCatalogIntegrationTest.publication;
import static com.company.hrms.astra.server.AdminCatalogIntegrationTest.tool;
import static com.company.hrms.astra.server.ServerIntegrationTest.api;
import static org.assertj.core.api.Assertions.assertThat;

class McpAdminIntegrationTest {
    private static final String ADMIN = "RL000001";
    private static final String EMPLOYEE = "RL000009";
    private static final String ROOT = "/api/v1/admin/mcp";
    private static final String NAME = "hr_contact_update";
    private static final String PATH = ROOT + "/tools/" + NAME + "/exposure";
    private static final String RULE = "/api/v1/admin/approval-rules/mock-" + NAME;
    private static final String ON = "{\"enabled\":true}";

    @Test
    void protectsBothDirectionsAndFiltersOnlySafeAuditColumns() throws Exception {
        try (var resources = new Infrastructure(); var gateway = new MockOpenAiGateway();
             var app = SpringApplication.run(AstraServerApplication.class, resources.arguments(gateway.url()))) {
            var client = api(app);
            client.get(ROOT + "/tools", EMPLOYEE, 403);
            client.get(ROOT + "/audits", EMPLOYEE, 403);
            client.put(PATH, EMPLOYEE, ON, 403);
            assertThat(client.get(ROOT + "/tools", ADMIN, 200)).hasSize(17)
                    .allMatch(row -> !row.get("exposed").asBoolean());
            assertThat(client.put(PATH, ADMIN, ON, 200).path("exposed").asBoolean()).isTrue();
            assertThat(client.delete(RULE, ADMIN, 409).toString()).contains("astra.mcp", NAME);
            assertThat(client.delete("/api/v1/admin/approval-groups/mock-hr-approvers", ADMIN, 409).toString())
                    .contains("astra.mcp", NAME);
            String plugin = "/api/v1/admin/plugins/hrms.profile/toggle";
            client.post(plugin, ADMIN, "{\"enabled\":false}", 200);
            assertThat(McpIntegrationTest.list(client, ADMIN).toString()).doesNotContain(NAME);
            McpIntegrationTest.rejected(client, NAME, "{}", "E_FORBIDDEN");
            // 两个普通助手均有独立兜底，仍不足以给 MCP 开放。
            for (var id : new String[]{"hr-self-service", "hr-manager-copilot"}) {
                client.post("/api/v1/admin/approval-rules", ADMIN, """
                        {"ruleId":"%s","agentId":"%s","groupId":"mock-hr-approvers","toolName":"hr_contact_update"}
                        """.formatted(id, id), 201);
            }
            client.delete(RULE, ADMIN, 204);
            assertThat(client.post(plugin, ADMIN, ON, 409).toString()).contains(NAME, "astra.mcp");
            client.put(PATH, ADMIN, "{\"enabled\":false}", 200);
            client.post(plugin, ADMIN, ON, 200);
            assertThat(client.put(PATH, ADMIN, ON, 409).toString()).contains(NAME, "astra.mcp");
            var jdbc = JdbcClient.create(app.getBean(DataSource.class));
            assertThat(jdbc.sql("SELECT enabled FROM mcp_tool_exposures").query(Boolean.class).single()).isFalse();
            assertThat(jdbc.sql("SELECT COUNT(*) FROM audit_logs WHERE target_type = 'mcp_tool'")
                    .query(Integer.class).single()).isEqualTo(2);

            var mapper = app.getBean(McpMapper.class);
            for (String trace : new String[]{"first", "last"}) {
                mapper.audit(new McpMapper.Call(trace, EMPLOYEE, "", NAME, false, McpMapper.Outcome.REJECTED,
                        "E_FORBIDDEN", null, null, 5));
            }
            var path = ROOT + "/audits?rlzy_id=" + EMPLOYEE + "&toolName=" + NAME + "&outcome=REJECTED&size=1";
            assertThat(client.get(path, ADMIN, 200).at("/0/traceId").asText()).isEqualTo("last");
            assertThat(client.get(path + "&page=2", ADMIN, 200).at("/0/traceId").asText()).isEqualTo("first");
            assertThat(client.get(path.replace(EMPLOYEE, ADMIN), ADMIN, 200)).isEmpty();
            client.get(path + "&page=0", ADMIN, 400);

            var tools = "/api/v1/admin/declarative-tools";
            var name = "ext_hr_admin_write";
            var resource = tools + "/" + name;
            var exposure = ROOT + "/tools/" + name + "/exposure";
            client.post("/api/v1/admin/approval-rules", ADMIN, """
                    {"ruleId":"ext","groupId":"mock-hr-approvers","toolName":"ext_hr_admin_write"}
                    """, 201);
            var draft = client.post(tools, ADMIN, tool(name, "/internal/api/apply", false), 201);
            client.put(exposure, ADMIN, ON, 404);
            var published = client.post(resource + "/publish", ADMIN, publication(draft), 200);
            client.put(exposure, ADMIN, ON, 200);
            String rule = "/api/v1/admin/approval-rules/ext";
            assertThat(client.delete(rule, ADMIN, 409).toString()).contains("astra.mcp", name);
            var disabled = client.post(resource + "/toggle", ADMIN, """
                    {"expectedUpdatedAt":%s,"enabled":false}
                    """.formatted(published.get("updatedAt")), 200);
            assertThat(McpIntegrationTest.list(client, ADMIN).toString()).doesNotContain(name);
            assertThat(McpIntegrationTest.text(McpIntegrationTest.call(client, ADMIN, name, "{}")))
                    .isEqualTo("E_FORBIDDEN");
            client.delete(rule, ADMIN, 204);
            var enable = """
                    {"expectedUpdatedAt":%s,"enabled":true}
                    """.formatted(disabled.get("updatedAt"));
            assertThat(client.post(resource + "/toggle", ADMIN, enable, 409).toString()).contains("astra.mcp", name);
            client.post("/api/v1/admin/approval-rules", ADMIN, """
                    {"ruleId":"ext","groupId":"mock-hr-approvers","toolName":"ext_hr_admin_write"}
                    """, 201);
            client.post(resource + "/toggle", ADMIN, enable, 200);
            assertThat(McpIntegrationTest.list(client, ADMIN).toString()).contains(name);
        }
    }
}
