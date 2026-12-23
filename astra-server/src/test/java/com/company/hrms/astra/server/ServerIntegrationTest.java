package com.company.hrms.astra.server;

import com.company.hrms.astra.core.InboxManager;
import com.company.hrms.astra.hr.http.HttpToolSpec;
import com.company.hrms.astra.hr.revision.HrExtensionCatalog;
import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.search.es7.Es7PolicySearchService;
import com.company.hrms.astra.search.es7.PolicySearchRequest;
import com.company.hrms.astra.server.identity.IdentityDirectory;
import com.company.hrms.astra.server.runtime.SessionRunner;
import com.company.hrms.astra.server.runtime.SessionRuntimeFactory;
import com.company.hrms.astra.spi.model.EmbeddingAdapter;
import com.company.hrms.astra.spi.tool.DeferLoading;
import com.company.hrms.astra.spi.tool.ReplayPolicy;
import com.company.hrms.astra.spi.tool.Sensitivity;
import com.company.hrms.astra.spi.tool.ToolMeta;
import com.company.hrms.astra.spi.tool.ToolSchema;
import com.company.hrms.astra.store.db.DbExtensionCatalog.Publication;
import com.company.hrms.astra.store.db.DbExtensionCatalog;
import com.company.hrms.astra.store.db.approval.ApprovalGroup;
import com.company.hrms.astra.store.db.approval.DbApprovalStore;
import com.company.hrms.astra.store.db.mapper.SessionMapper;
import com.company.hrms.astra.store.db.notify.DbNotifications;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.data.redis.RedisProperties;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.PayloadApplicationEvent;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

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
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class ServerIntegrationTest {
    private static final String EMPLOYEE = "RL000009";
    private static final String ADMIN = "RL000001";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Duration TIMEOUT = Duration.ofSeconds(20);
    private static final int REPLICA_REDIS_DB = 11;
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
             var application = launchReplica(resources, gateway, "read-writer");
             var subscriber = launchReplica(resources, gateway, "read-subscriber")) {
            assertThat(application.getBeansOfType(OpenAiEmbeddingModel.class)).isEmpty();
            assertThat(application.getBeansOfType(EmbeddingAdapter.class)).isEmpty();
            subscriber.getBean(SessionRunner.class).stop();
            var client = api(application);
            var reader = api(subscriber);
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

            var result = runConversation(client, reader, session);
            assertThat(result.lines().toString()).contains("text_delta", "已核对", "hr_policy_search", "hr_my_profile",
                    "hr_payslip", "请在界面查看", "turn/end").doesNotContain("net_pay", "gross_pay", "00000000009");
            assertThat(result.ids()).isSorted().doesNotHaveDuplicates().startsWith(1L);
            assertThat(result.lines().toString()).contains("\"assistantSeq\"", "\"offset\":0");
            assertThat(gateway.chat).hasSize(2);
            assertThat(gateway.chat.get(1).toString()).contains("年假与调休管理办法", "000****0009", "请在界面查看")
                    .doesNotContain("net_pay", "gross_pay", "00000000009");
            verifyDetailsAndTrace(client, session);
            var usage = client.get("/api/v1/admin/usage", ADMIN, 200);
            assertThat(usage).hasSize(1);
            assertThat(usage.at("/0/turnCount").asLong()).isEqualTo(1);
            assertThat(usage.at("/0/inputTokens").asLong()).isEqualTo(64);
            assertThat(usage.at("/0/outputTokens").asLong()).isEqualTo(14);
            assertThat(client.get("/api/v1/admin/usage", EMPLOYEE, 403).path("code").asText()).isEqualTo("E_FORBIDDEN");
            verifyReplayAndCancellation(client, reader, session, result, gateway);
            verifyTraceTampering(client, session, key, JdbcClient.create(application.getBean(javax.sql.DataSource.class)));
        }
    }

    @Test
    @Timeout(60)
    void hybridUsesEmbeddingsForBothSeedDocumentsAndQueries() throws Exception {
        try (var resources = new Infrastructure(); var gateway = MockOpenAiGateway.withEmbeddings()) {
            var args = new ArrayList<>(List.of(resources.arguments(gateway.url())));
            args.add("--astra.es7.retrieval-mode=hybrid");
            try (var app = SpringApplication.run(AstraServerApplication.class, args.toArray(String[]::new))) {
                int seedCalls = gateway.embeddingCalls.get();
                assertThat(seedCalls).isPositive();
                var actor = new Actor(EMPLOYEE, "测试员工", "D01", "部门", List.of("EMPLOYEE"));
                var search = app.getBean(Es7PolicySearchService.class);
                var hits = search.search(new PolicySearchRequest(actor, "年假申请", Set.of("leave")));
                assertThat(hits).extracting(hit -> hit.chunk().document().docId()).contains("mock-annual-leave");
                assertThat(gateway.embeddingCalls.get()).isEqualTo(seedCalls + 1);
            }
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
            bindWriteToAgent(catalog, application.getBean(DbExtensionCatalog.class));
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
            var intent = db.sql("SELECT data FROM events WHERE session_key = :key AND type = 'effect/intent'")
                    .param("key", leave.key()).query(String.class).list();
            var effect = db.sql("SELECT effect_id FROM mock_hrms_write_receipts WHERE operation = 'LEAVE_APPLY'")
                    .query(String.class).single();
            assertThat(intent.stream().map(DatabaseJson::read).filter(row -> effect.equals(row.path("effectId").asText())))
                    .hasSize(1);
            assertThat(db.sql("""
                    SELECT data FROM events
                    WHERE session_key = :key AND type = 'turn/start'
                    """).param("key", leave.key()).query(String.class).list().stream()
                    .map(DatabaseJson::read).filter(row -> "approval-resume".equals(row.path("trigger").asText()))
                    .map(row -> row.path("agentRevision").asInt())).containsExactly(1);

            var contact = submit(client, EMPLOYEE, "拒绝改电话");
            assertThat(contact.stream().lines().toString()).contains("parked");
            var pending = client.get(APPROVALS, ADMIN, 200).get(0);
            assertThat(pending.path("summary").asText()).contains("联系电话").doesNotContain(PHONE);
            assertThat(pending.toString()).doesNotContain(PHONE, "argsPreview");
            assertThat(pending.path("sessionKey").asText("")).isEmpty();
            String answerPath = APPROVALS + "/" + pending.path("decisionId").asText() + "/answer";
            try (var stream = client.stream(contact.path(), contact.lastSeq(), null, EMPLOYEE)) {
                var first = client.postStatus(answerPath, ADMIN, answer(false, 1));
                var second = client.postStatus(answerPath, HRBP, answer(false, 1));
                assertThat(List.of(first.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS),
                        second.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS))).containsExactlyInAnyOrder(200, 409);
                assertThat(read(stream, lines -> contains(lines, "turn/end")).lines().toString()).contains("申请被拒绝");
            }
            assertThat(receipts(db)).isEqualTo(1);
            var completed = client.get(APPROVALS + "?status=COMPLETED", ADMIN, 200);
            assertThat(completed.toString())
                    .contains("REJECTED", "CONSUMED").doesNotContain(PHONE);
            assertThat(completed).anySatisfy(item ->
                    assertThat(item.path("sessionKey").asText()).isEqualTo(leave.key()));
            assertThat(client.get("/api/v1/me", ADMIN, 200).path("pendingApprovals").asInt()).isZero();

            var denied = submit(client, EMPLOYEE, "越权申请");
            assertThat(denied.stream().lines().toString()).contains("E_DATA_SCOPE").doesNotContain("parked", "effect/intent");
            assertThat(client.get(APPROVALS, ADMIN, 200)).isEmpty();
            assertThat(receipts(db)).isEqualTo(1);
        }
    }

    @Test
    @Timeout(80)
    void wakesAnotherReplicaAndRestoresBothLiveStreamsAfterRedisDisconnect() throws Exception {
        String longReply = "薪".repeat(1799) + "🧾" + "详情🧾".repeat(1200);
        var drain = new DrainGate(new CountDownLatch(1), new CountDownLatch(1));
        try (var resources = new Infrastructure();
             var gateway = new MockOpenAiGateway(request -> {
                 var messages = request.path("messages");
                 var last = messages.get(messages.size() - 1);
                 if ("停机排空".equals(last.path("content").asText())) {
                     drain.holdModelReply();
                     return MockOpenAiGateway.propose("hr_my_profile", "{}");
                 }
                 if ("tool".equals(last.path("role").asText()) || "断线窗口消息".equals(last.path("content").asText())) {
                     return MockOpenAiGateway.reply(longReply);
                 }
                 return approvalChat(request);
             });
             var replicaA = launchReplica(resources, gateway, "approval-api");
             var replicaB = launchReplica(resources, gateway, "approval-worker")) {
            verifyRedisConnections(replicaA);
            verifyRedisConnections(replicaB);
            // 两节点的恢复扫描均推迟到测试窗口之后，且只有 B 有资格消费 A 接收的命令。
            replicaA.getBean(SessionRunner.class).stop();
            var apiA = api(replicaA);
            var apiB = api(replicaB);
            var db = JdbcClient.create(replicaA.getBean(javax.sql.DataSource.class));
            apiB.get("/api/v1/me/stream", null, 401);
            try (var badge = new LiveStream(apiB.events("/api/v1/me/stream?rlzy_id=" + EMPLOYEE, HRBP))) {
                badge.awaitCount(0);
                var parked = submit(apiA, ADMIN, "批准请假");
                assertThat(parked.stream().lines().toString()).contains("parked");
                assertParkedAndReleased(db, parked.key());
                assertThat(leaseHolder(db, parked)).startsWith("approval-worker-");
                badge.awaitCount(1);
                try (var queryBadge = new LiveStream(apiB.events("/api/v1/me/stream?rlzy_id=" + HRBP, null))) {
                    queryBadge.awaitCount(1);
                }
                String members = GROUPS + "/mock-hr-approvers/members";
                apiA.delete(members + "/" + HRBP, ADMIN, 204);
                badge.awaitCount(0);
                try (var conversation = new LiveStream(apiB.stream(parked.path(), parked.lastSeq(), null, ADMIN));
                     var remoteText = new LiveStream(apiA.stream(parked.path(), parked.lastSeq(), null, ADMIN))) {
                    verifyListenerRecovery(replicaA, replicaB, parked, badge, conversation);
                    var pending = apiA.get(APPROVALS, HRBP, 200).get(0);
                    String path = APPROVALS + "/" + pending.path("decisionId").asText() + "/answer";
                    apiA.post(path, HRBP, answer(true, 1), 200);
                    badge.awaitCount(0);
                    assertThat(remoteText.text(longReply.length())).isEqualTo(longReply);
                    assertThat(conversation.text(longReply.length())).isEqualTo(longReply);
                    assertThat(leaseHolder(db, parked)).startsWith("approval-worker-");
                    assertThat(receipts(db)).isEqualTo(1);

                    String drainingKey = apiA.post("/api/v1/sessions", EMPLOYEE,
                            "{\"agentId\":\"" + SELF_SERVICE + "\"}", 201).path("sessionKey").asText();
                    apiA.post("/api/v1/sessions/" + drainingKey + "/messages", EMPLOYEE, """
                            {"text":"停机排空","clientId":"web","commandId":"drain-step"}
                            """, 202);
                    verifyGracefulShutdown(replicaB, drain, badge, conversation);
                    assertThat(db.sql("SELECT type FROM events WHERE session_key = :key ORDER BY seq")
                            .param("key", drainingKey).query(String.class).list())
                            .containsSubsequence("step/start", "tool/result", "step/end").doesNotContain("turn/end");
                    assertThat(db.sql("SELECT expires_at <= CLOCK_TIMESTAMP() FROM writer_leases WHERE session_key = :key")
                            .param("key", drainingKey).query(Boolean.class).single()).isTrue();
                }
            }
        }
    }

    private static void verifyRedisConnections(ApplicationContext replica) {
        var config = replica.getBean(RedisProperties.class);
        // Compose 与测试进程共享 REDIS_PASSWORD，验证实际凭证绑定时不把值写入断言报告。
        String password = System.getenv().getOrDefault("REDIS_PASSWORD", "");
        assertThat(password.equals(config.getPassword())).as("Redis 密码绑定").isTrue();
        try (var connection = replica.getBean(RedisConnectionFactory.class).getConnection()) {
            assertThat(connection.ping()).isEqualTo("PONG");
            // Pub/Sub 本身跨库，必须通过服务端确认普通连接与订阅连接确实都选中了目标库。
            var clients = connection.serverCommands().getClientList().stream()
                    .filter(client -> config.getClientName().equals(client.getName())).toList();
            assertThat(clients).allSatisfy(client -> assertThat(client.getDatabaseId()).isEqualTo(REPLICA_REDIS_DB));
            assertThat(clients).extracting(client -> client.getChannelSubscribtions()).contains(0L, 1L);
        }
    }

    private static void verifyListenerRecovery(ConfigurableApplicationContext replicaA,
                                               ConfigurableApplicationContext replicaB,
                                               Submitted parked, LiveStream badge, LiveStream conversation) throws Exception {
        var subscription = replicaB.getBean(RedisMessageListenerContainer.class);
        var subscribed = new CountDownLatch(1);
        var restored = new CountDownLatch(2);
        var received = new CopyOnWriteArrayList<DbNotifications.Signal>();
        replicaB.addApplicationListener(event -> {
            if (event instanceof PayloadApplicationEvent<?> payload && payload.getPayload() instanceof DbNotifications.Listening) {
                subscribed.countDown();
                restored.countDown();
            }
            if (event instanceof PayloadApplicationEvent<?> payload && payload.getPayload() instanceof DbNotifications.Signal signal) {
                received.add(signal);
            }
        });
        var sessions = replicaA.getBean(SessionMapper.class);
        var identity = replicaA.getBean(IdentityDirectory.class).find(ADMIN).orElseThrow();
        var runtime = replicaA.getBean(SessionRuntimeFactory.class).commands(sessions.summary(parked.key()).orElseThrow(),
                identity);
        var member = new ApprovalGroup.Member("mock-hr-approvers", HRBP, "测试审批人", null);
        var tx = new TransactionTemplate(replicaA.getBean(PlatformTransactionManager.class));
        tx.executeWithoutResult(status -> {
            replicaA.getBean(DbApprovalStore.class).saveMember(member, ADMIN);
            assertThat(runtime.enqueue(new InboxManager.Command("web", "during-disconnect",
                    InboxManager.Kind.STEER, "断线窗口消息"))).isTrue();
            // 提交前让 B 退订，提交后重订，确保两个通知均丢失且不会被 Redis 重放。
            subscription.stop();
        });
        subscription.start();
        assertThat(subscribed.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isTrue();
        var recovered = conversation.await("ledger", data -> data.path("data").path("commandId").asText()
                .equals("during-disconnect"));
        assertThat(recovered.id()).isEqualTo(parked.lastSeq() + 1);
        badge.awaitCount(1);
        assertThat(received).noneMatch(signal -> signal.kind() == DbNotifications.Kind.LEDGER
                && parked.key().equals(signal.sessionKey()));
        assertThat(received).noneMatch(signal -> signal.kind() == DbNotifications.Kind.APPROVALS);

        // 仅断开当前测试 B 的订阅连接，验证客户端自动重连也会收到新的订阅确认。
        var factory = replicaB.getBean(RedisConnectionFactory.class);
        String name = replicaB.getEnvironment().getRequiredProperty("spring.data.redis.client-name");
        try (var connection = factory.getConnection()) {
            var commands = connection.serverCommands();
            var address = commands.getClientList().stream()
                    .filter(client -> name.equals(client.getName()) && client.getChannelSubscribtions() == 1)
                    .findFirst().orElseThrow().getAddressPort();
            int separator = address.lastIndexOf(':');
            commands.killClient(address.substring(0, separator), Integer.parseInt(address.substring(separator + 1)));
        }
        assertThat(restored.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isTrue();
    }

    private static String leaseHolder(JdbcClient db, Submitted session) {
        return db.sql("SELECT holder_pod FROM writer_leases WHERE session_key = :key")
                .param("key", session.key()).query(String.class).single();
    }

    private static ConfigurableApplicationContext launchReplica(Infrastructure resources, MockOpenAiGateway gateway,
                                                                String pod) {
        var arguments = new ArrayList<>(Arrays.asList(resources.arguments(gateway.url())));
        arguments.remove("--server.shutdown=immediate");
        arguments.add("--astra.pod-name=" + pod);
        arguments.add("--spring.data.redis.client-name=" + resources.id + "-" + pod);
        arguments.add("--REDIS_DB=" + REPLICA_REDIS_DB);
        arguments.add("--astra.runtime.recovery-interval-ms=120000");
        return SpringApplication.run(AstraServerApplication.class, arguments.toArray(String[]::new));
    }

    static Api api(ApplicationContext application) {
        return new Api(((ServletWebServerApplicationContext) application).getWebServer().getPort());
    }

    private static void verifyGracefulShutdown(ConfigurableApplicationContext replica, DrainGate drain, LiveStream... streams)
            throws Exception {
        assertThat(drain.entered().await(TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isTrue();
        var runner = replica.getBean(SessionRunner.class);
        var stopped = CompletableFuture.runAsync(replica::close);
        try {
            for (int attempt = 0; runner.isRunning() && attempt < 250; attempt++) {
                Thread.sleep(20);
            }
            assertThat(runner.isRunning()).isFalse();
        } finally {
            drain.release().countDown();
        }
        stopped.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
        for (var stream : streams) {
            assertThat(stream.await("reconnect", data -> true).data().path("reason").asText()).isEqualTo("shutdown");
        }
    }

    private record DrainGate(CountDownLatch entered, CountDownLatch release) {
        void holdModelReply() {
            entered.countDown();
            try {
                if (!release.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS)) {
                    throw new IllegalStateException("测试未进入排空阶段");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            }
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
        // 会话本人也不能借提问作答入口跳过真正的业务审批。
        client.post("/api/v1/sessions/" + leave.key() + "/questions/" + pending.get("decisionId").asText() + "/answer",
                ADMIN, "{\"action\":\"SKIP\",\"expectedRevision\":1}", 403);
        client.post(path, EMPLOYEE, answer(true, 1), 403);
        client.post(path, ADMIN, answer(true, 1), 403);
        client.post(path, ADMIN, answer(false, 1), 403);
        client.post(path, HRBP, answer(true, 2), 409);

        String members = GROUPS + "/mock-hr-approvers/members";
        client.delete(members + "/" + HRBP, ADMIN, 204);
        assertThat(client.get(APPROVALS, HRBP, 200)).isEmpty();
        client.post(path, HRBP, answer(true, 1), 403);
        client.post(members, ADMIN, JSON.createObjectNode().put("rlzy_id", HRBP).toString(), 200);

        publishNextRevision(client);
        try (var stream = client.stream(leave.path(), leave.lastSeq(), null, ADMIN)) {
            assertThat(client.post(path, HRBP, answer(true, 1), 200).path("revision").asInt()).isEqualTo(2);
            assertThat(read(stream, lines -> contains(lines, "turn/end")).lines().toString())
                    .contains("approval-resume", "receipt_id");
        }
        client.post(path, HRBP, answer(true, 1), 409);
    }

    private static void publishNextRevision(Api client) throws Exception {
        String resource = "/api/v1/admin/agents/" + SELF_SERVICE;
        var row = client.get(resource, ADMIN, 200);
        var saved = client.put(resource + "/draft", ADMIN, """
                {"expectedUpdatedAt":%s,"draft":{"persona":"审批挂起期间发布的新角色","primaryModel":"fixture-model",
                 "maxSteps":8,"streaming":true,"tools":["hr_contact_update","hr_leave_apply"],"skills":[]}}
                """.formatted(row.get("updatedAt")), 200);
        var published = client.post(resource + "/publish", ADMIN, """
                {"expectedUpdatedAt":%s,"changelog":"验证回合锁定"}
                """.formatted(saved.get("updatedAt")), 200);
        assertThat(published.path("activeRevision").asInt()).isEqualTo(2);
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

    private static void bindWriteToAgent(HrExtensionCatalog catalog, DbExtensionCatalog extensions) {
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
        assertThat(client.get("/api/v1/me?rlzy_id=" + ADMIN, null, 200).path("agents")).hasSize(4)
                .extracting(row -> row.path("name").asText())
                .containsExactlyInAnyOrder("员工自助场景", "部门经理场景", "HRBP 专员场景", "招聘管理场景");
        var configuredAdmin = client.get("/api/v1/me", "RL000010", 200);
        assertThat(configuredAdmin.path("roles").toString()).contains("ADMIN", "EMPLOYEE");
        assertThat(configuredAdmin.path("dataScope").asText()).isEqualTo("ALL");
    }

    private static StreamResult runConversation(Api client, Api reader, String session) throws Exception {
        try (var stream = reader.stream(session, 0, null)) {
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
        assertThat(timeline.path("runState").asText()).isEqualTo("IDLE");
        assertThat(timeline.path("headSeq").asLong()).isPositive();
        var citations = new ArrayList<JsonNode>();
        timeline.path("entries").forEach(entry -> entry.path("citations").forEach(citations::add));
        assertThat(citations).anySatisfy(citation -> {
            assertThat(citation.path("title").asText()).contains("年假与调休管理办法");
            assertThat(citation.path("sectionPath").asText()).isNotBlank();
            assertThat(citation.path("version").asText()).isNotBlank();
            assertThat(citation.path("content").asText()).isNotBlank();
        });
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
        assertThat(trace.toString()).contains("promptSections", "toolSchemas", "core.safety", "hr_payslip",
                        "受保护的工具结果")
                .doesNotContain("gross_pay", "net_pay", "rawArguments", "argsPreview", "\"uiDetails\"", "detailsEnc");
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
            assertThat(request.path("model").asText()).isNotBlank();
            assertThat(request.at("/usage/inputTokens").asLong()).isEqualTo(32);
            assertThat(request.at("/usage/outputTokens").asLong()).isEqualTo(7);
        });
        var entries = trace.path("entries");
        for (var row : entries) {
            if (!row.path("request").isObject()) {
                continue;
            }
            int costSeq = row.at("/request/usage/settledSeq").asInt();
            assertThat(entries.path(costSeq - 1).at("/event/sourceEventSeqs/0").asLong())
                    .isEqualTo(row.at("/event/seq").asLong());
        }
    }

    private static void verifyTraceTampering(Api client, String session, String key, JdbcClient db) throws Exception {
        long requestSeq = db.sql("""
                SELECT MIN(seq) FROM events WHERE session_key = :key AND type = 'request/header'
                """).param("key", key).query(Long.class).single();
        var header = db.sql("SELECT data FROM events WHERE session_key = :key AND seq = :seq")
                .param("key", key).param("seq", requestSeq).query(String.class).single();
        assertThat(db.sql("UPDATE content_blobs SET payload = '[]' WHERE sha256_hex = :hash")
                .param("hash", DatabaseJson.read(header).path("promptSectionsBlobHash").asText()).update()).isEqualTo(1);
        assertThat(client.get(session + "/trace", EMPLOYEE, 409).at("/detail/faultSeq").asLong()).isEqualTo(requestSeq);

        assertThat(db.sql("""
                UPDATE events SET data = '{"private":"TAMPERED_PAYLOAD"}'
                WHERE session_key = :key AND seq = 1
                """).param("key", key).update()).isEqualTo(1);
        var failure = client.get(session + "/trace", EMPLOYEE, 409);
        assertThat(failure.path("code").asText()).isEqualTo("E_LEDGER_INTEGRITY");
        assertThat(failure.path("detail")).isEqualTo(JSON.createObjectNode().put("faultSeq", 1));
        assertThat(failure.toString()).doesNotContain("TAMPERED_PAYLOAD", "entries", "promptSections");
        assertThat(client.get(session + "/trace", ADMIN, 403).has("detail")).isFalse();
    }

    private static void verifyReplayAndCancellation(Api client, Api reader, String session, StreamResult first,
                                                     MockOpenAiGateway gateway) throws Exception {
        long finalSeq = first.ids().get(first.ids().size() - 1);
        try (var replay = reader.stream(session, 0, finalSeq - 1)) {
            var caughtUp = read(replay, lines -> contains(lines, "id:" + finalSeq));
            assertThat(caughtUp.ids()).containsExactly(finalSeq);
        }
        try (var second = reader.stream(session, finalSeq, null)) {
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

    record SseFrame(String event, long id, JsonNode data) {
    }

    static final class LiveStream implements AutoCloseable {
        private final InputStream stream;
        private final BufferedReader reader;

        LiveStream(InputStream stream) {
            this.stream = stream;
            reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
        }

        void awaitCount(int count) throws Exception {
            var frame = await("pending_approvals", data -> data.path("pendingApprovals").asInt(-1) == count);
            assertThat(frame.data()).isEqualTo(JSON.createObjectNode().put("pendingApprovals", count));
        }

        String text(int length) throws Exception {
            var text = new StringBuilder();
            long assistantSeq = 0;
            while (text.length() < length) {
                var frame = await("text_delta", data -> true);
                assertThat(frame.id()).isZero();
                assertThat(frame.data().path("offset").asInt(-1)).isEqualTo(text.length());
                long seq = frame.data().path("assistantSeq").asLong();
                assertThat(seq).isPositive();
                if (assistantSeq != 0) {
                    assertThat(seq).isEqualTo(assistantSeq);
                }
                assistantSeq = seq;
                text.append(frame.data().path("text").textValue());
            }
            return text.toString();
        }

        SseFrame await(String event, Predicate<JsonNode> matches) throws Exception {
            return CompletableFuture.supplyAsync(() -> {
                try {
                    SseFrame frame;
                    do {
                        frame = next();
                    } while (!event.equals(frame.event()) || !matches.test(frame.data()));
                    return frame;
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                }
            }).get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
        }

        private SseFrame next() throws IOException {
            String event = "";
            long id = 0;
            for (String line; (line = reader.readLine()) != null; ) {
                if (line.startsWith("event:")) {
                    event = line.substring(6).strip();
                } else if (line.startsWith("id:")) {
                    id = Long.parseLong(line.substring(3).strip());
                } else if (line.startsWith("data:")) {
                    var data = JSON.readTree(line.substring(5));
                    assertThat(reader.readLine()).isEmpty();
                    return new SseFrame(event, id, data);
                }
            }
            throw new AssertionError("SSE 提前结束");
        }

        @Override
        public void close() throws IOException {
            try {
                stream.close();
            } finally {
                reader.close();
            }
        }
    }

    static final class Api {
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

        JsonNode rpc(String path, String rlzyId, String data, int status) throws Exception {
            return json(request(path, rlzyId).header("Content-Type", "application/json")
                    .header("Accept", "application/json, text/event-stream")
                    .POST(HttpRequest.BodyPublishers.ofString(data)), status);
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
            return events(builder);
        }

        InputStream events(String path, String rlzyId) throws Exception {
            return events(request(path, rlzyId).header("Accept", "text/event-stream"));
        }

        private InputStream events(HttpRequest.Builder builder) throws Exception {
            var response = transport.send(builder.GET().build(), HttpResponse.BodyHandlers.ofInputStream());
            assertThat(response.statusCode()).isEqualTo(200);
            return response.body();
        }

        HttpRequest.Builder request(String path, String rlzyId) {
            var builder = HttpRequest.newBuilder(URI.create(base + path)).timeout(TIMEOUT);
            return rlzyId == null ? builder : builder.header("X-Rlzy-Id", rlzyId);
        }

        JsonNode json(HttpRequest.Builder request, int status) throws Exception {
            var response = transport.send(request.build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).as("HTTP %s %s", response.uri().getPath(), response.body()).isEqualTo(status);
            return JSON.readTree(response.body());
        }
    }

    static final class Infrastructure implements AutoCloseable {
        private final String id = "astra_server_it_" + UUID.randomUUID().toString().replace("-", "");
        private final String dbUrl = System.getenv().getOrDefault("ASTRA_DB_IT_URL", "jdbc:gaussdb://localhost:5432/hrms_astra");
        private final String dbUsername = System.getenv().getOrDefault("ASTRA_DB_IT_USER", "astra");
        private final String dbPassword = System.getenv().getOrDefault("ASTRA_DB_IT_PASSWORD", "Astra@2026");
        private final String esUrl = System.getenv().getOrDefault("ASTRA_ES7_IT_URL", "http://localhost:9200");

        private final JdbcClient admin = JdbcClient.create(new DriverManagerDataSource(dbUrl, dbUsername, dbPassword));

        Infrastructure() {
            admin.sql("CREATE SCHEMA " + id).update();
        }

        String[] arguments(String gateway) {
            String separator = dbUrl.contains("?") ? "&" : "?";
            return new String[] {"--server.port=0", "--management.server.port=0", "--server.shutdown=immediate",
                    "--astra.runtime.retention-cron=-", "--astra.redis.channel-prefix=" + id,
                    "--spring.datasource.url=" + dbUrl + separator + "currentSchema=" + id,
                    "--spring.datasource.username=" + dbUsername, "--spring.datasource.password=" + dbPassword,
                    "--spring.datasource.driver-class-name=com.huawei.gaussdb.jdbc.Driver",
                    // 两种 Profile 下都将旧 Spring AI 夹具绑定到默认档位，避免访问真实模型。
                    "--astra.llm.default-provider=deepseek", "--astra.llm.providers.deepseek.enabled=true",
                    "--astra.llm.providers.deepseek.base-url=${spring.ai.openai.base-url}",
                    "--astra.llm.providers.deepseek.api-key=fixture",
                    "--astra.llm.providers.deepseek.completions-path=/v1/chat/completions",
                    "--astra.llm.providers.deepseek.model=${spring.ai.openai.chat.options.model}",
                    "--astra.llm.providers.intranet.enabled=false",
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
                admin.sql("DROP SCHEMA " + id + " CASCADE").update();
            }
        }
    }
}
