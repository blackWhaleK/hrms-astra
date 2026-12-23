package com.company.hrms.astra.server;

import com.company.hrms.astra.server.ServerIntegrationTest.Api;
import com.company.hrms.astra.server.ServerIntegrationTest.Infrastructure;
import com.company.hrms.astra.store.db.mapper.McpMapper;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.jdbc.core.simple.JdbcClient;

import javax.sql.DataSource;

import static com.company.hrms.astra.server.AdminCatalogIntegrationTest.publication;
import static com.company.hrms.astra.server.AdminCatalogIntegrationTest.tool;
import static com.company.hrms.astra.server.McpIntegrationTest.*;
import static com.company.hrms.astra.server.ServerIntegrationTest.api;
import static org.assertj.core.api.Assertions.assertThat;

class McpAdminIntegrationTest {
    private static final String ROOT = "/api/v1/admin/mcp";
    private static final String SCENES = ROOT + "/scenes";
    private static final String NAME = "hr_contact_update";
    private static final String PATH = SCENES + "/" + SELF + "/exposure";
    private static final String RULE = "/api/v1/admin/approval-rules/mock-" + NAME;
    private static final String ON = "{\"enabled\":true}";
    private static final String OFF = "{\"enabled\":false}";

    @Test
    void protectsBothDirectionsAndFiltersOnlySafeAuditColumns() throws Exception {
        try (var resources = new Infrastructure(); var gateway = new MockOpenAiGateway();
             var app = SpringApplication.run(AstraServerApplication.class, resources.arguments(gateway.url()))) {
            var client = api(app);
            client.get(SCENES, EMPLOYEE, 403);
            client.get(ROOT + "/audits", EMPLOYEE, 403);
            client.put(PATH, EMPLOYEE, ON, 403);
            client.put(PATH, ADMIN, "{}", 400);
            client.put(PATH, ADMIN, "{\"enabled\":null}", 400);
            client.put(PATH, ADMIN, "{\"enabled\":\"true\"}", 400);
            client.put(SCENES + "/unknown/exposure", ADMIN, ON, 404);
            var scenes = client.get(SCENES, ADMIN, 200);
            assertThat(scenes).hasSize(4).allMatch(row -> !row.get("exposed").asBoolean());
            var self = client.put(PATH, ADMIN, ON, 200);
            assertThat(self.path("exposed").asBoolean()).isTrue();
            assertThat(self.path("endpointPath").asText()).isEqualTo("/mcp/" + SELF);
            assertThat(self.path("name").asText()).isEqualTo("员工自助场景");
            assertThat(self.path("allowedRoles").toString()).contains("EMPLOYEE");
            assertThat(self.path("activeRevision").asInt()).isPositive();
            assertThat(self.path("covered").asBoolean()).isTrue();
            assertThat(self.path("tools")).hasSize(10).allMatch(row -> row.has("source") && row.has("revision")
                    && row.has("meta") && row.path("enabled").asBoolean() && row.path("covered").asBoolean()
                    && !row.has("snapshot"));
            assertThat(client.delete(RULE, ADMIN, 409).toString()).contains(SELF, NAME);
            assertThat(client.delete("/api/v1/admin/approval-groups/mock-hr-approvers", ADMIN, 409).toString())
                    .contains(SELF, NAME);
            String plugin = "/api/v1/admin/plugins/hrms.profile/toggle";
            client.post(plugin, ADMIN, OFF, 200);
            assertThat(list(client, ADMIN).toString()).doesNotContain(NAME);
            rejected(client, NAME, "{}", "E_FORBIDDEN");
            assertThat(client.delete(RULE, ADMIN, 409).toString()).contains(NAME, SELF);
            client.post(plugin, ADMIN, ON, 200);
            assertThat(list(client, ADMIN).toString()).contains(NAME);
            verifySceneFallback(client);
            client.put(PATH, ADMIN, OFF, 200);
            var jdbc = JdbcClient.create(app.getBean(DataSource.class));
            assertThat(jdbc.sql("SELECT enabled FROM mcp_scene_exposures").query(Boolean.class).single()).isFalse();
            assertThat(jdbc.sql("SELECT COUNT(*) FROM audit_logs WHERE target_type = 'mcp_scene' AND target_id = 'hr-self-service'")
                    .query(Integer.class).single()).isEqualTo(2);

            var mapper = app.getBean(McpMapper.class);
            for (String trace : new String[]{"first", "last", "other"}) {
                String agentId = trace.equals("other") ? RECRUIT : SELF;
                mapper.audit(new McpMapper.Call(trace, agentId, EMPLOYEE, "", NAME, false, McpMapper.Outcome.REJECTED,
                        "E_FORBIDDEN", null, null, 5));
            }
            var path = ROOT + "/audits?agentId=" + SELF + "&rlzy_id=" + EMPLOYEE + "&toolName=" + NAME
                    + "&outcome=REJECTED&size=1";
            assertThat(client.get(path, ADMIN, 200).at("/0/traceId").asText()).isEqualTo("last");
            assertThat(client.get(path + "&page=2", ADMIN, 200).at("/0/traceId").asText()).isEqualTo("first");
            assertThat(client.get(path.replace(SELF, RECRUIT), ADMIN, 200).at("/0/traceId").asText()).isEqualTo("other");
            assertThat(client.get(path.replace(EMPLOYEE, ADMIN), ADMIN, 200)).isEmpty();
            client.get(path + "&page=0", ADMIN, 400);
        }
    }

    private static void verifySceneFallback(Api client) throws Exception {
        // 将通用兜底替换为两个场景各自的规则，确保经理场景的规则不能覆盖员工自助场景。
        String rules = "/api/v1/admin/approval-rules";
        String fallback = """
                {"ruleId":"%s","agentId":"%s","groupId":"mock-hr-approvers","toolName":"hr_contact_update"}
                """;
        for (var id : new String[]{SELF, "hr-manager-copilot"}) {
            client.post(rules, ADMIN, fallback.formatted(id, id), 201);
        }
        client.delete(RULE, ADMIN, 204);
        String path = "/api/v1/admin/agents/" + SELF;
        var current = client.get(path, ADMIN, 200);
        var disabled = client.post(path + "/toggle", ADMIN, """
                {"expectedUpdatedAt":%s,"enabled":false}
                """.formatted(current.get("updatedAt")), 200);
        assertThat(list(client, ADMIN)).isEmpty();
        rejected(client, NAME, "{}", "E_FORBIDDEN");
        client.delete(rules + "/" + SELF, ADMIN, 204);
        String enable = """
                {"expectedUpdatedAt":%s,"enabled":true}
                """.formatted(disabled.get("updatedAt"));
        var conflict = client.post(path + "/toggle", ADMIN, enable, 409);
        var gap = conflict.at("/detail/missingApprovalCoverage/0");
        assertThat(gap.path("agentId").asText()).isEqualTo(SELF);
        assertThat(gap.path("toolName").asText()).isEqualTo(NAME);
        assertThat(client.get(SCENES, ADMIN, 200)).anyMatch(scene -> SELF.equals(scene.path("agentId").asText())
                && scene.path("exposed").asBoolean() && !scene.path("enabled").asBoolean()
                && !scene.path("covered").asBoolean());
        client.post(rules, ADMIN, fallback.formatted(SELF, SELF), 201);
        client.post(path + "/toggle", ADMIN, enable, 200);
        assertThat(list(client, ADMIN).toString()).contains(NAME);
    }

    @Test
    void blocksLocalAndInteractiveEvenWithStaleExposureAndAuditsRejection() throws Exception {
        try (var resources = new Infrastructure(); var gateway = new MockOpenAiGateway();
             var app = SpringApplication.run(AstraServerApplication.class, resources.arguments(gateway.url()))) {
            var client = api(app);
            var jdbc = JdbcClient.create(app.getBean(DataSource.class));
            var mapper = app.getBean(McpMapper.class);
            for (String tool : new String[]{"file_write", "ask_user_question"}) {
                String scene = "scene-" + tool.replace('_', '-');
                WorkspaceQuestionIntegrationTest.publish(client, scene, tool);
                String url = SCENES + "/" + scene + "/exposure";
                var error = client.put(url, ADMIN, ON, 400);
                assertThat(error.path("code").asText()).isEqualTo("E_RELATION");
                assertThat(error.at("/detail/blockedTools/0").asText()).isEqualTo(tool);
                assertThat(mapper.scenes(scene).get(0).exposed()).isFalse();
                assertThat(jdbc.sql("SELECT detail FROM audit_logs WHERE target_id = ? AND action = 'REJECT_EXPOSURE'")
                        .param(scene).query(String.class).single()).contains(tool);
                // 模拟遗留脏开关，目录与执行入口都必须独立拒绝。
                mapper.insertExposure(new McpMapper.Exposure(scene, true, ADMIN));
                assertThat(list(client, ADMIN, scene)).isEmpty();
                assertThat(text(call(client, ADMIN, scene, tool, "{}"))).isEqualTo("E_FORBIDDEN");
                assertThat(jdbc.sql("SELECT outcome FROM mcp_call_audits WHERE agent_id = ? AND tool_name = ?")
                        .param(scene).param(tool).query(String.class).single()).isEqualTo("REJECTED");
                client.put(url, ADMIN, OFF, 200);
            }
            assertThat(jdbc.sql("SELECT COUNT(*) FROM sessions").query(Integer.class).single()).isZero();
            expose(client, SELF, true);
            String path = "/api/v1/admin/agents/" + SELF;
            var version = client.get(path, ADMIN, 200);
            var saved = client.put(path + "/draft", ADMIN, """
                    {"expectedUpdatedAt":%s,"draft":{"persona":"测试","primaryModel":"test-model","maxSteps":8,
                     "streaming":true,"tools":["file_write","ask_user_question"],"skills":[]}}
                    """.formatted(version.get("updatedAt")), 200);
            var error = client.post(path + "/publish", ADMIN, publication(saved), 400);
            assertThat(error.at("/detail/blockedTools").toString()).contains("ask_user_question", "file_write");
            assertThat(client.get(path, ADMIN, 200).get("activeRevision")).isEqualTo(version.get("activeRevision"));
        }
    }

    @Test
    void checksPublishedScenesAndRevalidatesDisabledHttpBindings() throws Exception {
        try (var resources = new Infrastructure(); var gateway = new MockOpenAiGateway();
             var app = SpringApplication.run(AstraServerApplication.class, resources.arguments(gateway.url()))) {
            var client = api(app);
            var unpublished = client.post("/api/v1/admin/agents", ADMIN, """
                    {"id":"preview","name":"待发布场景","allowedRoles":["ADMIN"],"draft":{"persona":"测试",
                     "primaryModel":"test-model","maxSteps":8,"streaming":false,"tools":["hr_my_profile"],"skills":[]}}
                    """, 201);
            client.put(SCENES + "/preview/exposure", ADMIN, ON, 400);
            assertThat(client.get(SCENES, ADMIN, 200)).hasSize(5);
            var preview = client.post("/api/v1/admin/agents/preview/publish", ADMIN, publication(unpublished), 200);
            client.post("/api/v1/admin/agents/preview/toggle", ADMIN, """
                    {"expectedUpdatedAt":%s,"enabled":false}
                    """.formatted(preview.get("updatedAt")), 200);
            client.put(SCENES + "/preview/exposure", ADMIN, ON, 400);
            var tools = "/api/v1/admin/declarative-tools";
            var name = "ext_hr_admin_write";
            var resource = tools + "/" + name;
            String rule = "/api/v1/admin/approval-rules/ext";
            String fallback = """
                    {"ruleId":"ext","groupId":"mock-hr-approvers","toolName":"ext_hr_admin_write"}
                    """;
            client.post("/api/v1/admin/approval-rules", ADMIN, fallback, 201);
            var draft = client.post(tools, ADMIN, tool(name, "/internal/api/apply", false), 201);
            var published = client.post(resource + "/publish", ADMIN, publication(draft), 200);
            publishSelf(client, name);
            client.put(PATH, ADMIN, ON, 200);
            assertThat(client.delete(rule, ADMIN, 409).toString()).contains(SELF, name);
            var disabled = client.post(resource + "/toggle", ADMIN, """
                    {"expectedUpdatedAt":%s,"enabled":false}
                    """.formatted(published.get("updatedAt")), 200);
            assertThat(list(client, ADMIN).toString()).doesNotContain(name);
            assertThat(text(call(client, ADMIN, name, "{}"))).isEqualTo("E_FORBIDDEN");
            assertThat(client.delete(rule, ADMIN, 409).toString()).contains(SELF, name);
            var enable = """
                    {"expectedUpdatedAt":%s,"enabled":true}
                    """.formatted(disabled.get("updatedAt"));
            client.post(resource + "/toggle", ADMIN, enable, 200);
            assertThat(list(client, ADMIN).toString()).contains(name);
        }
    }
}
