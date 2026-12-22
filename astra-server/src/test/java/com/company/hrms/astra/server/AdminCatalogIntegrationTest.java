package com.company.hrms.astra.server;

import com.company.hrms.astra.server.ServerIntegrationTest.Infrastructure;
import com.company.hrms.astra.spi.model.EmbeddingAdapter;
import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.SpringApplication;
import org.springframework.jdbc.core.simple.JdbcClient;

import javax.sql.DataSource;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static com.company.hrms.astra.server.ServerIntegrationTest.api;
import static org.assertj.core.api.Assertions.assertThat;

class AdminCatalogIntegrationTest {
    private static final String ADMIN = "RL000001";
    private static final String EMPLOYEE = "RL000009";
    private static final String AGENTS = "/api/v1/admin/agents";
    private static final String DRAFT = """
            {"persona":"校验草稿与发布","primaryModel":"test-model","maxSteps":8,
             "streaming":false,"tools":["hr_my_profile"],"skills":["hr-leave-review"]}
            """;

    @Test
    void rejectsSystemSceneIdsBeforeCreatingDrafts() throws Exception {
        try (var resources = new Infrastructure(); var gateway = new MockOpenAiGateway();
             var application = SpringApplication.run(AstraServerApplication.class, resources.arguments(gateway.url()))) {
            var client = api(application);
            String scene = """
                    {"id":"%s","name":"场景标识测试","allowedRoles":["ADMIN"],"draft":%s}
                    """;
            for (String id : List.of("astra.mcp", "astra.default", "astra.future")) {
                var error = client.post(AGENTS, ADMIN, scene.formatted(id, DRAFT), 400);
                assertThat(error.path("code").asText()).isEqualTo("E_RELATION");
                client.get(AGENTS + "/" + id, ADMIN, 404);
            }
            client.post(AGENTS, ADMIN, scene.formatted("astra-team.demo", DRAFT), 201);
        }
    }

    @Test
    @Timeout(60)
    void agentDraftIsPrivateAndConcurrentEditsCannotOverwritePublishedVersions() throws Exception {
        try (var resources = new Infrastructure(); var gateway = new MockOpenAiGateway();
             var application = SpringApplication.run(AstraServerApplication.class, resources.arguments(gateway.url()))) {
            var client = api(application);
            String id = "admin-integration";
            String path = AGENTS + "/" + id;
            assertThat(client.get(AGENTS, EMPLOYEE, 403).path("code").asText()).isEqualTo("E_FORBIDDEN");
            var created = client.post(AGENTS, ADMIN, """
                    {"id":"%s","name":"测试助手","allowedRoles":["ADMIN","EMPLOYEE"],"draft":%s}
                    """.formatted(id, DRAFT), 201);
            assertThat(created.path("activeRevision").asInt()).isZero();
            assertThat(client.get(AGENTS, ADMIN, 200)).anySatisfy(row ->
                    assertThat(row.path("id").asText()).isEqualTo(id));
            assertThat(client.get("/api/v1/me", EMPLOYEE, 200).path("agents").toString()).doesNotContain(id);
            client.post("/api/v1/sessions", EMPLOYEE, "{\"agentId\":\"" + id + "\"}", 403);
            var preview = client.post(path + "/preview-prompt", ADMIN, DRAFT, 200);
            assertThat(preview.path("promptSections").toString()).contains("core.safety", "agent.persona", "runtime.context");
            var versionOne = client.post(path + "/publish", ADMIN, publication(created), 200);
            assertThat(versionOne.path("activeRevision").asInt()).isEqualTo(1);
            assertThat(client.get("/api/v1/me", EMPLOYEE, 200).path("agents").toString()).contains(id);
            var edit = """
                    {"expectedUpdatedAt":%s,"draft":%s}
                    """.formatted(versionOne.get("updatedAt"), DRAFT.replace("校验草稿与发布", "修改后的提示词"));
            var saved = client.put(path + "/draft", ADMIN, edit, 200);
            assertThat(client.put(path + "/draft", ADMIN, edit, 409).path("code").asText())
                    .isEqualTo("E_VERIFICATION_REQUIRED");
            client.post(path + "/publish", ADMIN, publication(versionOne), 409);
            var versionTwo = client.post(path + "/publish", ADMIN, publication(saved), 200);
            assertThat(versionTwo.path("activeRevision").asInt()).isEqualTo(2);
            var diff = client.get(path + "/diff?from=1&to=2", ADMIN, 200);
            assertThat(diff.at("/from/preview/promptSections/1/text").asText()).isEqualTo("校验草稿与发布");
            assertThat(diff.at("/to/preview/promptSections/1/text").asText()).isEqualTo("修改后的提示词");
            assertThat(diff.at("/to/preview/promptSections/1/sha256").asText())
                    .isNotEqualTo(diff.at("/from/preview/promptSections/1/sha256").asText());
            var rolledBack = client.post(path + "/rollback", ADMIN, """
                    {"expectedUpdatedAt":%s,"revision":1}
                    """.formatted(versionTwo.get("updatedAt")), 200);
            assertThat(rolledBack.path("activeRevision").asInt()).isEqualTo(1);
            assertThat(client.get(path + "/revisions", ADMIN, 200)).hasSize(2);
            assertThat(application.getBeansOfType(EmbeddingAdapter.class)).isEmpty();
            verifyPolicyAdministration(client);
            verifyPluginAndSkillAdministration(client);
            var jdbc = JdbcClient.create(application.getBean(DataSource.class));
            assertThat(client.get("/api/v1/admin/audit?targetType=agent", ADMIN, 200).toString())
                    .contains(id, "ROLLBACK", "revision").doesNotContain("校验草稿与发布", "管理端集成验收");
            client.get("/api/v1/admin/audit", EMPLOYEE, 403);
            assertThat(jdbc.sql("SELECT action FROM audit_logs WHERE target_id = :id ORDER BY id")
                    .param("id", id).query(String.class).list())
                    .containsExactly("CREATE", "PUBLISH", "SAVE_DRAFT", "PUBLISH", "ROLLBACK");
            assertThat(jdbc.sql("SELECT COUNT(*) FROM agent_revisions WHERE agent_id = :id AND static_prompt_sections IS NOT NULL")
                    .param("id", id).query(Integer.class).single()).isEqualTo(2);
        }
    }

    @Test
    @Timeout(60)
    void testsOnlyAllowedReadDraftsAndRejectsAnUncoveredWritePublication() throws Exception {
        var called = new AtomicInteger();
        var upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/", request -> {
            called.incrementAndGet();
            var data = "{\"payload\":{\"phone\":\"13600009999\"},\"extra\":\"hidden\"}".getBytes(StandardCharsets.UTF_8);
            request.sendResponseHeaders(200, data.length);
            try (var body = request.getResponseBody()) {
                body.write(data);
            }
        });
        upstream.start();
        try (var resources = new Infrastructure(); var gateway = new MockOpenAiGateway()) {
            var arguments = new ArrayList<>(List.of(resources.arguments(gateway.url())));
            arguments.add("--astra.hrms.base-url=http://127.0.0.1:" + upstream.getAddress().getPort());
            arguments.add("--astra.hrms.allowed-hosts=127.0.0.1");
            arguments.add("--astra.hrms.test-path-prefixes=/internal/api");
            try (var app = SpringApplication.run(AstraServerApplication.class, arguments.toArray(String[]::new))) {
                var client = api(app);
                String tools = "/api/v1/admin/declarative-tools";
                var read = client.post(tools, ADMIN, tool("ext_hr_admin_lookup", "/internal/api/status", true), 201);
                assertThat(client.get(tools, ADMIN, 200)).anySatisfy(row ->
                        assertThat(row.path("id").asText()).isEqualTo("ext_hr_admin_lookup"));
                var response = client.post(tools + "/ext_hr_admin_lookup/test", ADMIN, sample(read), 200);
                assertThat(response.path("mode").asText()).isEqualTo("ONLINE");
                assertThat(response.path("projectedResult").asText()).contains("136****9999")
                        .doesNotContain("13600009999", "hidden");
                var blocked = client.post(tools, ADMIN, tool("ext_hr_admin_outside", "/internal/apix/status", true), 201);
                client.post(tools + "/ext_hr_admin_outside/test", ADMIN, sample(blocked), 403);
                var write = client.post(tools, ADMIN, tool("ext_hr_admin_write", "/internal/api/apply", false), 201);
                var offline = client.post(tools + "/ext_hr_admin_write/test", ADMIN, sample(write), 200);
                assertThat(offline.path("mode").asText()).isEqualTo("OFFLINE");
                assertThat(offline.path("path").asText()).isEqualTo("/internal/api/apply");
                assertThat(called.get()).isEqualTo(1);
                var rejected = client.post(tools + "/ext_hr_admin_write/publish", ADMIN, publication(write), 409);
                assertThat(rejected.at("/detail/missingApprovalCoverage/0/toolName").asText()).isEqualTo("ext_hr_admin_write");
                assertThat(client.get(tools + "/ext_hr_admin_write/revisions", ADMIN, 200)).isEmpty();
                assertThat(client.post(tools + "/ext_hr_admin_lookup/publish", ADMIN, publication(read), 200)
                        .path("activeRevision").asInt()).isEqualTo(1);
            }
        } finally {
            upstream.stop(0);
        }
    }

    private static void verifyPluginAndSkillAdministration(ServerIntegrationTest.Api client) throws Exception {
        String plugins = "/api/v1/admin/plugins";
        assertThat(client.get(plugins, ADMIN, 200)).hasSize(7);
        client.get(plugins, EMPLOYEE, 403);
        String toggle = plugins + "/hrms.profile/toggle";
        assertThat(client.post(toggle, ADMIN, "{\"enabled\":false}", 200).path("enabled").asBoolean()).isFalse();
        assertThat(client.post(toggle, ADMIN, "{\"enabled\":true}", 200).path("enabled").asBoolean()).isTrue();
        String skills = "/api/v1/admin/skills";
        String resource = skills + "/admin-skill";
        String draft = "{\"description\":\"技能描述\",\"markdownBody\":\"第一版步骤\",\"activationMode\":\"ON_DEMAND\"}";
        var created = client.post(skills, ADMIN, """
                {"id":"admin-skill","name":"审批指导","draft":%s}
                """.formatted(draft), 201);
        assertThat(client.get(skills, ADMIN, 200)).anySatisfy(row ->
                assertThat(row.path("id").asText()).isEqualTo("admin-skill"));
        var first = client.post(resource + "/publish", ADMIN, publication(created), 200);
        var saved = client.put(resource + "/draft", ADMIN, """
                {"expectedUpdatedAt":%s,"draft":%s}
                """.formatted(first.get("updatedAt"), draft.replace("第一版", "第二版").replace("ON_DEMAND", "ALWAYS")), 200);
        var second = client.post(resource + "/publish", ADMIN, publication(saved), 200);
        assertThat(second.path("activeRevision").asInt()).isEqualTo(2);
        var diff = client.get(resource + "/diff?from=1&to=2", ADMIN, 200);
        assertThat(diff.at("/from/activationMode").asText()).isEqualTo("ON_DEMAND");
        assertThat(diff.at("/to/markdownBody").asText()).isEqualTo("第二版步骤");
        var rolledBack = client.post(resource + "/rollback", ADMIN, """
                {"expectedUpdatedAt":%s,"revision":1}
                """.formatted(second.get("updatedAt")), 200);
        assertThat(rolledBack.path("activeRevision").asInt()).isEqualTo(1);
        var disabled = client.post(resource + "/toggle", ADMIN, """
                {"expectedUpdatedAt":%s,"enabled":false}
                """.formatted(rolledBack.get("updatedAt")), 200);
        assertThat(disabled.path("enabled").asBoolean()).isFalse();
        assertThat(client.get(resource + "/revisions", ADMIN, 200)).hasSize(2);
    }

    private static void verifyPolicyAdministration(ServerIntegrationTest.Api client) throws Exception {
        String documents = "/api/v1/admin/policy-documents";
        String path = documents + "/admin-policy";
        String input = """
                {"docId":"admin-policy","title":"访客制度","category":"employee-guidance","visibility":"ALL",
                 "rawContent":"# 访客制度\\n请先登记。"}
                """;
        client.get(documents, EMPLOYEE, 403);
        var seeds = client.get(documents, ADMIN, 200);
        assertThat(seeds).hasSize(8).allSatisfy(doc ->
                assertThat(doc.path("indexStatus").asText()).isEqualTo("INDEXED"));
        var created = client.post(documents, ADMIN, input, 201);
        assertThat(created.path("indexStatus").asText()).isEqualTo("INDEXED");
        assertThat(client.get(documents, ADMIN, 200).toString()).contains("admin-policy").doesNotContain("请先登记");
        var raw = client.get(path, ADMIN, 200);
        assertThat(raw.path("rawContent").asText()).contains("请先登记");
        String replacement = input.replace("\"visibility\":\"ALL\"", "\"visibility\":\"HR\"")
                .replace("{", "{\"expectedVersion\":" + created.get("version") + ",");
        var updated = client.put(path, ADMIN, replacement, 200);
        assertThat(updated.path("indexStatus").asText()).isEqualTo("INDEXED");
        assertThat(updated.path("visibility").asText()).isEqualTo("HR");
        assertThat(updated.path("version")).isNotEqualTo(created.path("version"));
        client.put(path, ADMIN, replacement, 409);
        assertThat(client.post(path + "/reindex", ADMIN, "{}", 200).path("indexStatus").asText()).isEqualTo("INDEXED");
    }

    static String tool(String name, String path, boolean readOnly) {
        return """
                {"id":"%s","name":"试调工具","draft":{"description":"试调验证",
                 "inputSchema":{"type":"object","additionalProperties":false},
                 "meta":{"readOnly":%s,"outward":%s,"destructive":false,"replay":"%s","sensitivity":"L2",
                         "requiredRoles":["ADMIN"],"verifiesTools":[],"deferLoading":"AUTO","invalidArgumentLimit":2},
                 "http":{"method":"%s","pathTemplate":"%s","responseJsonPath":"$.payload","maskFields":{"phone":"PHONE"}}}}
                """.formatted(name, readOnly, !readOnly, readOnly ? "SAFE" : "IDEMPOTENT",
                readOnly ? "GET" : "POST", path);
    }

    private static String sample(JsonNode row) {
        return """
                {"expectedUpdatedAt":%s,"arguments":{}}
                """.formatted(row.get("updatedAt"));
    }

    static String publication(JsonNode row) {
        return """
                {"expectedUpdatedAt":%s,"changelog":"管理端集成验收"}
                """.formatted(row.get("updatedAt"));
    }
}
