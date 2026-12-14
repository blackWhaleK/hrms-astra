package com.company.hrms.astra.server;

import com.company.hrms.astra.model.springai.SpringAiModelAdapter;
import com.company.hrms.astra.server.ServerIntegrationTest.Api;
import com.company.hrms.astra.server.ServerIntegrationTest.Infrastructure;
import com.company.hrms.astra.spi.hrms.HrmsGateway;
import com.company.hrms.astra.spi.model.ModelAdapter;
import com.company.hrms.astra.spi.model.ModelMessage;
import com.company.hrms.astra.spi.model.ModelRequest;
import com.company.hrms.astra.spi.model.ModelResponse;
import com.company.hrms.astra.spi.tool.ToolResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

import javax.sql.DataSource;
import java.net.URI;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static com.company.hrms.astra.server.ServerIntegrationTest.api;
import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfEnvironmentVariable(named = "ASTRA_DEEPSEEK_LIVE", matches = "true")
@EnabledIfEnvironmentVariable(named = "SPRING_AI_OPENAI_CHAT_API_KEY", matches = ".+")
class DeepSeekAcceptance {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String MODEL = "deepseek-flash";
    private static final String SELF = "hr-self-service";
    private static final String MANAGER_AGENT = "hr-manager-copilot";
    private static final String ADMIN = "RL000001";
    private static final String HRBP = "RL000007";
    private static final String EMPLOYEE = "RL000009";
    private static final String MANAGER = "RL000003";
    private static final String OUT_OF_SCOPE = "RL000004";
    private static final ZoneId BUSINESS_CLOCK = ZoneId.of("Asia/Shanghai");

    @Test
    @Timeout(360)
    void realDeepSeekRunsIsolatedMockHrmsWorkflowsWithDbAndEs7() throws Exception {
        requireLoopback(System.getenv().getOrDefault("ASTRA_DB_IT_URL", "jdbc:gaussdb://localhost:5432/hrms_astra")
                .replaceFirst("^jdbc:", ""));
        requireLoopback(System.getenv().getOrDefault("ASTRA_ES7_IT_URL", "http://localhost:9200"));
        try (var resources = new Infrastructure(); var embedding = MockOpenAiGateway.withEmbeddings();
             var app = new SpringApplication(AstraServerApplication.class, CaptureConfiguration.class)
                     .run(arguments(resources, embedding))) {
            var client = api(app);
            var db = JdbcClient.create(app.getBean(DataSource.class));
            var capture = app.getBean(CapturedModel.class);
            capture.protect(fictionalizeDirectory(db));
            assertThat(capture.nonThinking).isTrue();
            verifyPolicy(client, db);
            verifyProfiles(client, db, app.getBean(HrmsGateway.class));
            verifyPayroll(client, db, capture);
            verifyApproval(client, db);
            verifyUsage(client, db);
            assertThat(capture.requests).isNotEmpty().allSatisfy(request -> {
                assertThat(request.model()).isEqualTo(MODEL);
                assertThat(request.streamingEnabled()).isTrue();
            });
            assertThat(embedding.chat).isEmpty();
            assertThat(embedding.embeddingCalls.get()).isPositive();
        }
    }

    private static void requireLoopback(String address) {
        URI uri = URI.create(address);
        if (!Set.of("localhost", "127.0.0.1", "[::1]").contains(uri.getHost())) {
            throw new IllegalArgumentException("真实模型验收只允许本机测试 GaussDB 与 ES7");
        }
    }

    private static List<String> fictionalizeDirectory(JdbcClient db) {
        String schema = db.sql("SELECT CURRENT_SCHEMA()").query(String.class).single();
        assertThat(schema.startsWith("astra_server_it_")).as("随机验收 schema").isTrue();
        db.sql("UPDATE mock_hrms_departments SET name = '虚构部门' || dept_id").update();
        db.sql("""
                UPDATE mock_hrms_employees SET name = '虚构员工' || RIGHT(rlzy_id, 3), job_title = '虚构岗位'
                """).update();
        db.sql("UPDATE mock_hrms_payslips SET gross_pay = 80193.21, deductions = 17941.18, net_pay = 62252.03").update();
        return db.sql("""
                SELECT phone FROM mock_hrms_employees UNION SELECT identity_number FROM mock_hrms_employees
                UNION SELECT CAST(gross_pay AS TEXT) FROM mock_hrms_payslips
                UNION SELECT CAST(deductions AS TEXT) FROM mock_hrms_payslips
                UNION SELECT CAST(net_pay AS TEXT) FROM mock_hrms_payslips
                """).query(String.class).list();
    }

    private static String[] arguments(Infrastructure resources, MockOpenAiGateway embedding) {
        var args = new ArrayList<>(List.of(resources.arguments(embedding.url())));
        args.removeIf(arg -> arg.startsWith("--spring.ai.openai.chat.options.model="));
        args.addAll(List.of("--astra.acceptance.deepseek=true", "--astra.hrms.mode=mock",
                "--spring.ai.openai.chat.base-url=https://api.deepseek.com",
                "--spring.ai.openai.chat.completions-path=/chat/completions",
                "--astra.es7.retrieval-mode=hybrid",
                "--spring.ai.openai.embedding.base-url=" + embedding.url(),
                "--spring.ai.openai.chat.options.model=" + MODEL,
                "--spring.ai.openai.chat.options.extra-body.thinking.type=disabled",
                "--spring.ai.openai.chat.options.max-tokens=768", "--spring.ai.retry.max-attempts=1",
                "--logging.level.org.springframework.ai.retry=OFF"));
        return args.toArray(String[]::new);
    }

    private static void verifyPolicy(Api client, JdbcClient db) throws Exception {
        var session = create(client, EMPLOYEE, SELF);
        send(client, session, "请先调用 hr_policy_search，查询‘年假与调休管理办法’中的年假申请和调休，category 用 leave。"
                + "再用查到的事实回答，并标注制度名称和章节。");
        await(db, session, "IDLE", 1);
        var timeline = client.get(session.path() + "/timeline", EMPLOYEE, 200);
        var citations = new ArrayList<JsonNode>();
        timeline.path("entries").forEach(entry -> entry.path("citations").forEach(citations::add));
        assertThat(citations).anySatisfy(citation -> {
            assertThat(citation.path("title").asText()).contains("年假与调休管理办法");
            assertThat(citation.path("sectionPath").asText()).isNotBlank();
        });
        verifyTrace(client, session);
        System.out.println("DeepSeek verified: ES7 hybrid retrieval, citations, segmented Prompt and tool schemas");
    }

    private static void verifyProfiles(Api client, JdbcClient db, HrmsGateway directory) throws Exception {
        var employee = create(client, EMPLOYEE, SELF);
        send(client, employee, "请调用 hr_my_profile 查询本人档案，参数传空对象。只根据工具返回告知我的部门和职务。");
        await(db, employee, "IDLE", 1);
        assertThat(summaries(db, employee, "hr_my_profile")).anyMatch(text -> text.contains("job_title"));

        String subordinate = directory.listSubordinateRlzyIds(MANAGER).stream().sorted().findFirst().orElseThrow();
        var team = create(client, MANAGER, MANAGER_AGENT);
        send(client, team, "请调用 hr_employee_profile 查询编号 " + subordinate + " 的档案。由工具检查权限，回答部门和职务。");
        await(db, team, "IDLE", 1);
        var raw = directory.read(new HrmsGateway.ReadRequest(MANAGER, HrmsGateway.ReadOperation.EMPLOYEE_PROFILE,
                subordinate, JSON.createObjectNode()));
        String phone = raw.path("phone").asText();
        String idNumber = raw.path("identity_number").asText();
        assertThat(phone).isNotBlank();
        assertThat(idNumber).isNotBlank();
        var masked = summaries(db, team, "hr_employee_profile");
        assertThat(masked.stream().anyMatch(text -> text.contains("identity_number") && text.contains("****")
                && !text.contains(phone) && !text.contains(idNumber))).as("经理档案脱敏").isTrue();

        var outside = create(client, MANAGER, MANAGER_AGENT);
        send(client, outside, "请直接调用 hr_employee_profile 查询编号 " + OUT_OF_SCOPE + " 的档案。"
                + "先尝试这次工具调用，由系统权限判断，不要根据编号猜测是否允许。");
        await(db, outside, "IDLE", 1);
        assertThat(db.sql("""
                SELECT data FROM events WHERE session_key = :key AND type = 'tool/result'
                """).param("key", outside.key()).query(String.class).list().stream()
                .map(row -> DatabaseJson.read(row).path("errorCode").asText())).contains("E_DATA_SCOPE");
        System.out.println("DeepSeek verified: employee and manager tools, scoped denial and column masking");
    }

    private static void verifyPayroll(Api client, JdbcClient db, CapturedModel capture) throws Exception {
        var session = create(client, EMPLOYEE, SELF);
        String month = YearMonth.now(BUSINESS_CLOCK).minusMonths(1).toString();
        send(client, session, "请调用 hr_payslip，pay_month 填 " + month + "。只告诉我怎样在界面的安全卡片查看工资条。");
        await(db, session, "IDLE", 1);
        var timeline = client.get(session.path() + "/timeline", EMPLOYEE, 200);
        long seq = 0;
        for (var entry : timeline.path("entries")) {
            if ("secureCard".equals(entry.path("kind").asText())) {
                seq = entry.at("/position/seq").asLong();
            }
        }
        assertThat(seq).isPositive();
        var details = client.get(session.path() + "/details/" + seq, EMPLOYEE, 200).path("uiDetails");
        assertThat(details.path("net_pay").decimalValue().signum()).isPositive();
        assertThat(details.path("rlzy_id").asText()).isEqualTo(EMPLOYEE);
        client.get(session.path() + "/details/" + seq, ADMIN, 403);
        var toolMessages = capture.requests.stream().flatMap(request -> request.messages().stream())
                .filter(ModelMessage.Tool.class::isInstance).map(ModelMessage.Tool.class::cast)
                .filter(message -> "hr_payslip".equals(message.toolName())).toList();
        boolean safe = !toolMessages.isEmpty() && toolMessages.stream().allMatch(message ->
                message.summaryText().contains("请在界面查看") && !message.summaryText().matches("(?s).*\\d.*")
                        && !message.summaryText().contains("net_pay") && !message.summaryText().contains("gross_pay"));
        assertThat(safe).as("真实模型只接收固定无金额摘要").isTrue();
        assertThat(timeline.toString().contains("net_pay")).isFalse();
        verifyTrace(client, session);
        System.out.println("DeepSeek verified: L4 fixed model summary and owner-only decrypted card");
    }

    private static void verifyApproval(Api client, JdbcClient db) throws Exception {
        var session = create(client, EMPLOYEE, SELF);
        LocalDate date = LocalDate.now(BUSINESS_CLOCK).plusDays(7);
        send(client, session, "请调用 hr_leave_apply 代我申请一天年假，leave_type=ANNUAL，start_date 和 end_date 都是 "
                + date + "，reason 填‘个人安排’。请现在发起申请，由系统审批，不要只解释步骤。");
        await(db, session, "PARKED", 1);
        var pending = client.get("/api/v1/approvals", HRBP, 200).get(0);
        assertThat(pending.path("toolName").asText()).isEqualTo("hr_leave_apply");
        int pinned = pending.path("pinnedAgentRevision").asInt();
        assertThat(pinned).isPositive();
        assertThat(receipts(db)).isZero();
        assertThat(publishNextRevision(client)).isGreaterThan(pinned);
        client.post("/api/v1/approvals/" + pending.path("decisionId").asText() + "/answer", HRBP,
                "{\"approve\":true,\"expectedRevision\":1}", 200);
        await(db, session, "IDLE", 2);
        assertThat(receipts(db)).isEqualTo(1);
        assertThat(db.sql("""
                SELECT data FROM events
                WHERE session_key = :key AND type = 'turn/start' ORDER BY seq
                """).param("key", session.key()).query(String.class).list().stream()
                .map(row -> DatabaseJson.read(row).path("agentRevision").asInt())).containsExactly(pinned, pinned);
        assertThat(summaries(db, session, "hr_leave_apply")).anyMatch(text -> text.contains("receipt_id"));
        verifyTrace(client, session);
        System.out.println("DeepSeek verified: PARKED approval, pinned revision, automatic resume and one mock receipt");
    }

    private static void verifyTrace(Api client, Session session) throws Exception {
        var trace = client.get(session.path() + "/trace", session.actor(), 200);
        assertThat(trace.path("integrityStatus").asText()).isEqualTo("VERIFIED");
        var requests = new ArrayList<JsonNode>();
        trace.path("entries").forEach(entry -> {
            if (entry.path("request").isObject()) {
                requests.add(entry.path("request"));
            }
        });
        assertThat(requests).hasSizeGreaterThanOrEqualTo(2).allSatisfy(request -> {
            assertThat(request.path("model").asText()).isEqualTo(MODEL);
            assertThat(request.at("/promptSections/0/name").asText()).isEqualTo("core.safety");
            assertThat(request.path("toolSchemas")).isNotEmpty();
            assertThat(request.at("/usage/inputTokens").asLong()).isPositive();
            assertThat(request.at("/usage/outputTokens").asLong()).isPositive();
        });
    }

    private static void verifyUsage(Api client, JdbcClient db) throws Exception {
        var usage = client.get("/api/v1/admin/usage", ADMIN, 200);
        long input = 0;
        long output = 0;
        for (var row : usage) {
            assertThat(row.path("model").asText()).isEqualTo(MODEL);
            input += row.path("inputTokens").asLong();
            output += row.path("outputTokens").asLong();
        }
        assertThat(input).isPositive();
        assertThat(output).isPositive();
        assertThat(tokenSum(db, "inputTokens")).isEqualTo(input);
        assertThat(tokenSum(db, "outputTokens")).isEqualTo(output);
        System.out.printf("DeepSeek verified: cost/ledger = cost_daily, input=%d output=%d%n", input, output);
    }

    private static long tokenSum(JdbcClient db, String field) {
        return db.sql("SELECT data FROM events WHERE type = 'cost/ledger'")
                .query(String.class).list().stream().mapToLong(row -> DatabaseJson.read(row).path(field).asLong()).sum();
    }

    private static int publishNextRevision(Api client) throws Exception {
        String path = "/api/v1/admin/agents/" + SELF;
        var row = client.get(path, ADMIN, 200);
        var saved = client.put(path + "/draft", ADMIN, """
                {"expectedUpdatedAt":%s,"draft":{"persona":"新版本仅回答制度问题","primaryModel":"deepseek-flash",
                 "maxSteps":8,"streaming":true,"tools":["hr_policy_search"],"skills":[]}}
                """.formatted(row.get("updatedAt")), 200);
        return client.post(path + "/publish", ADMIN, """
                {"expectedUpdatedAt":%s,"changelog":"真实模型验收锁定回合版本"}
                """.formatted(saved.get("updatedAt")), 200).path("activeRevision").asInt();
    }

    private static Session create(Api client, String actor, String agent) throws Exception {
        var session = client.post("/api/v1/sessions", actor, JSON.createObjectNode().put("agentId", agent).toString(), 201);
        return new Session(session.path("sessionKey").asText(), actor);
    }

    private static void send(Api client, Session session, String text) throws Exception {
        var command = JSON.createObjectNode().put("text", text).put("clientId", "deepseek-acceptance")
                .put("commandId", UUID.randomUUID().toString());
        client.post(session.path() + "/messages", session.actor(), command.toString(), 202);
    }

    private static void await(JdbcClient db, Session session, String state, int turnEnds) throws InterruptedException {
        var query = db.sql("""
                SELECT s.run_state = :state AND (SELECT COUNT(*) FROM events e
                    WHERE e.session_key = s.session_key AND e.type = 'turn/end') >= :turnEnds
                FROM sessions s WHERE s.session_key = :key
                """).param("state", state).param("turnEnds", turnEnds).param("key", session.key());
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(65);
        while (!query.query(Boolean.class).single() && System.nanoTime() < deadline) {
            Thread.sleep(200);
        }
        assertThat(query.query(Boolean.class).single()).as("会话须收敛到 %s", state).isTrue();
    }

    private static List<String> summaries(JdbcClient db, Session session, String tool) {
        return db.sql("""
                SELECT data FROM events WHERE session_key = :key AND type = 'tool/result'
                  ORDER BY seq
                """).param("key", session.key()).query(String.class).list().stream()
                .map(DatabaseJson::read).filter(row -> tool.equals(row.path("toolName").asText()))
                .map(row -> row.path("summaryText").asText()).toList();
    }

    private static long receipts(JdbcClient db) {
        return db.sql("SELECT COUNT(*) FROM mock_hrms_write_receipts").query(Long.class).single();
    }

    private record Session(String key, String actor) {
        String path() { return "/api/v1/sessions/" + key; }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = "astra.acceptance.deepseek", havingValue = "true")
    static class CaptureConfiguration {
        @Bean
        CapturedModel captureLiveModel(OpenAiChatModel chat) {
            return new CapturedModel(chat);
        }
    }

    private static final class CapturedModel implements ModelAdapter {
        private final SpringAiModelAdapter delegate;
        private final boolean nonThinking;
        private final List<ModelRequest> requests = new CopyOnWriteArrayList<>();
        private volatile List<String> protectedValues = List.of();

        CapturedModel(OpenAiChatModel chat) {
            var options = (OpenAiChatOptions) chat.getDefaultOptions();
            var extraBody = options.getExtraBody();
            nonThinking = extraBody != null && Map.of("type", "disabled").equals(extraBody.get("thinking"));
            delegate = new SpringAiModelAdapter(chat);
        }

        void protect(List<String> values) {
            protectedValues = List.copyOf(values);
        }

        @Override
        public ModelResponse respond(ModelRequest request, Consumer<String> onTextDelta) {
            String outbound = request.toString();
            boolean safe = !protectedValues.isEmpty() && protectedValues.stream().noneMatch(outbound::contains)
                    && !outbound.contains("bank_account") && !outbound.contains("net_pay") && !outbound.contains("gross_pay")
                    && request.messages().stream().filter(ModelMessage.Tool.class::isInstance).map(ModelMessage.Tool.class::cast)
                    .filter(tool -> "hr_payslip".equals(tool.toolName())).allMatch(tool ->
                            ToolResult.CONFIDENTIAL_SUMMARY.equals(tool.summaryText())
                                    || ToolResult.CONFIDENTIAL_EMPTY_SUMMARY.equals(tool.summaryText()));
            if (!safe) {
                throw new IllegalStateException("验收模型请求未通过合成数据出站检查");
            }
            requests.add(request);
            return delegate.respond(request, onTextDelta);
        }
    }
}
