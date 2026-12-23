package com.company.hrms.astra.server;

import com.company.hrms.astra.server.ServerIntegrationTest.Api;
import com.company.hrms.astra.server.ServerIntegrationTest.Infrastructure;
import com.company.hrms.astra.server.runtime.SessionRunner;
import com.company.hrms.astra.store.db.mapper.SessionMapper;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static com.company.hrms.astra.server.AdminCatalogIntegrationTest.publication;
import static com.company.hrms.astra.server.McpIntegrationTest.*;
import static com.company.hrms.astra.server.ServerIntegrationTest.api;
import static com.company.hrms.astra.server.WorkspaceFileIntegrationTest.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

class WorkspaceQuestionIntegrationTest {
    private static final String QUESTIONS = """
            {"questions":[{"id":"q","question":"选择格式","options":["Markdown","Excel"]}]}
            """;
    private static final String SKIP = """
            {"action":"SKIP","expectedRevision":1}
            """;
    @TempDir Path root;

    @Test
    void onlyOwnerCanResumeOnOtherReplicaWithReferencesInsteadOfFileContents() throws Exception {
        var requests = new AtomicInteger();
        try (var resources = new Infrastructure();
             var model = new MockOpenAiGateway(request -> requests.getAndIncrement() % 2 == 0
                     ? MockOpenAiGateway.propose("ask_user_question", QUESTIONS) : MockOpenAiGateway.reply("确认完成"));
             var writer = launch(resources, model, "worker");
             var receiver = launch(resources, model, "receiver")) {
            // 接收作答的一端停掉调度，另一端扫描延迟两分钟，测试窗口内只能通过 Redis 唤醒。
            receiver.getBean(SessionRunner.class).stop();
            var client = api(receiver);
            publish(client, "clarify", "ask_user_question");
            upload(client, "memo.txt", BODY.getBytes(UTF_8), 201);
            verifyAnswer(writer, client, """
                    {"action":"ANSWER","expectedRevision":1,"answers":[{"id":"q","selected":["Excel"]}]}
                    """);
            verifyAnswer(writer, client, """
                    {"action":"ANSWER","expectedRevision":1,"freeText":"生成周报"}
                    """);
            verifyAnswer(writer, client, SKIP);
            assertThat(model.chat).hasSize(6);
            assertThat(model.chat.get(0).path("messages").toString()).contains("attachments", "uploads/memo.txt",
                    "fileName", "sizeBytes", "format").doesNotContain("M9_FILE_BODY");
            assertThat(model.chat.get(1).path("messages").toString()).contains("selected", "Excel");
            assertThat(model.chat.get(3).path("messages").toString()).contains("生成周报");
            assertThat(model.chat.get(5).path("messages").toString()).contains("跳过");
        }
    }

    private ConfigurableApplicationContext launch(Infrastructure resources, MockOpenAiGateway model, String pod) {
        var args = new ArrayList<>(List.of(resources.arguments(model.url())));
        args.add("--astra.workspace.root=" + root);
        args.add("--astra.pod-name=" + pod);
        args.add("--astra.runtime.recovery-interval-ms=120000");
        return SpringApplication.run(AstraServerApplication.class, args.toArray(String[]::new));
    }

    static void publish(Api client, String scene, String tool) throws Exception {
        String agents = "/api/v1/admin/agents";
        var created = client.post(agents, ADMIN, """
                {"id":"%s","name":"测试场景","allowedRoles":["ADMIN","EMPLOYEE"],
                 "draft":{"persona":"处理文件","primaryModel":"test-model","streaming":true,"maxSteps":8,
                          "tools":["%s"],"skills":[]}}
                """.formatted(scene, tool), 201);
        client.post(agents + "/" + scene + "/publish", ADMIN, publication(created), 200);
    }

    private static void verifyAnswer(ConfigurableApplicationContext app, Api client, String answer) throws Exception {
        String key = client.post("/api/v1/sessions", EMPLOYEE, "{\"agentId\":\"clarify\"}", 201).get("sessionKey").asText();
        String path = "/api/v1/sessions/" + key;
        String body = """
                {"text":"分析附件","attachments":["uploads/memo.txt"],"clientId":"question","commandId":"%s"}
                """.formatted(UUID.randomUUID());
        client.post(path + "/messages", EMPLOYEE, body.replace("uploads/memo.txt", "../other.txt"), 403);
        client.post(path + "/messages", EMPLOYEE, body.replace("memo.txt", "missing.txt"), 400);
        String extra = "\"uploads/memo.txt\",";
        var rejected = client.post(path + "/messages", EMPLOYEE, body.replace("[", "[" + extra.repeat(20)), 400);
        assertThat(rejected.path("code").asText()).isEqualTo("E_RELATION");
        client.post(path + "/messages", EMPLOYEE, body.replace("[", "[" + extra.repeat(19)), 202);
        var parked = await(client, path, "PARKED");
        var sessions = app.getBean(SessionMapper.class);
        assertThat(sessions.runnableByKey(key)).isEmpty();
        assertThat(client.get("/api/v1/approvals", EMPLOYEE, 200)).isEmpty();
        assertThat(client.get("/api/v1/me", ADMIN, 200).get("pendingApprovals").asInt()).isZero();
        assertThat(client.get("/api/v1/admin/reconcile", ADMIN, 200)).isEmpty();
        String id = parked.findValue("decisionId").asText();
        String url = path + "/questions/" + id + "/answer";
        assertThat(client.post(url, ADMIN, answer, 403).path("code").asText()).isEqualTo("E_FORBIDDEN");
        client.post(path + "/questions/wrong/answer", EMPLOYEE, answer, 403);
        client.post(url, EMPLOYEE, SKIP.replace("1", "9"), 409);
        client.post(url, EMPLOYEE, """
                {"action":"ANSWER","expectedRevision":1,"answers":[{"id":"q","selected":["invalid"]}]}
                """, 400);
        if (answer.equals(SKIP)) {
            // 最后一次挂起期间发布移除了提问工具的新版本，续跑仍须使用原快照。
            String scene = "/api/v1/admin/agents/clarify";
            var version = client.get(scene, ADMIN, 200);
            var saved = client.put(scene + "/draft", ADMIN, """
                    {"expectedUpdatedAt":%s,"draft":{"persona":"新修订","primaryModel":"changed","maxSteps":8,
                     "streaming":true,"tools":["hr_my_profile"],"skills":[]}}
                    """.formatted(version.get("updatedAt")), 200);
            client.post(scene + "/publish", ADMIN, publication(saved), 200);
        }
        var committed = client.post(url, EMPLOYEE, answer, 200);
        assertThat(committed.get("revision").asInt()).isEqualTo(2);
        var completed = await(client, path, "IDLE");
        var card = completed.findParent("questions");
        assertThat(card.path("status").asText()).isEqualTo(answer.equals(SKIP) ? "REJECTED" : "CONSUMED");
        if (answer.equals(SKIP)) {
            assertThat(card.hasNonNull("response")).isFalse();
        } else if (answer.contains("freeText")) {
            assertThat(card.at("/response/freeText").asText()).isEqualTo("生成周报");
        } else {
            assertThat(card.at("/response/answers/0/selected/0").asText()).isEqualTo("Excel");
        }
        var reply = completed.get("entries").get(completed.get("entries").size() - 1);
        assertThat(reply.path("text").asText()).isEqualTo("确认完成");
        assertThat(reply.path("model").asText()).isNotBlank();
        assertThat(reply.path("elapsedMs").asLong(-1)).isNotNegative();
        assertThat(sessions.summary(key).orElseThrow().lastAgentRevision()).isEqualTo(1);
        client.post(url, EMPLOYEE, answer, 409);
        var db = JdbcClient.create(app.getBean(DataSource.class));
        assertThat(db.sql("SELECT holder_pod FROM writer_leases WHERE session_key = ?").param(key)
                .query(String.class).single()).startsWith("worker-");
        assertThat(db.sql("SELECT COUNT(*) FROM events WHERE session_key = ? AND type = 'tool/result' AND trust = 'UNTRUSTED'")
                .param(key).query(Integer.class).single()).isEqualTo(1);
    }

    private static JsonNode await(Api client, String path, String state) throws Exception {
        for (int attempt = 0; attempt < 200; attempt++) {
            var timeline = client.get(path + "/timeline", EMPLOYEE, 200);
            if (state.equals(timeline.get("runState").asText())) {
                return timeline;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("未到达 " + state);
    }
}
