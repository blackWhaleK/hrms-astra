package com.company.hrms.astra.hr;

import com.company.hrms.astra.core.AgentRevision;
import com.company.hrms.astra.core.InboxManager;
import com.company.hrms.astra.core.RevisionPinResolver;
import com.company.hrms.astra.core.SessionRuntime;
import com.company.hrms.astra.hr.gateway.MockHrmsGateway;
import com.company.hrms.astra.hr.http.HttpToolSpec;
import com.company.hrms.astra.hr.revision.HrDefaultAgents;
import com.company.hrms.astra.hr.revision.HrExtensionCatalog;
import com.company.hrms.astra.hr.revision.HrExtensionCatalog.AgentDraft;
import com.company.hrms.astra.protocol.Aes256Gcm;
import com.company.hrms.astra.spi.loop.LoopContext.InputBoundary;
import com.company.hrms.astra.spi.loop.StepOutcome;
import com.company.hrms.astra.spi.model.ModelAdapter;
import com.company.hrms.astra.spi.model.ModelMessage;
import com.company.hrms.astra.spi.model.ModelResponse;
import com.company.hrms.astra.spi.model.ModelToolCall;
import com.company.hrms.astra.spi.skill.ActivationMode;
import com.company.hrms.astra.spi.skill.SkillDef;
import com.company.hrms.astra.spi.tool.DeferLoading;
import com.company.hrms.astra.spi.tool.ReplayPolicy;
import com.company.hrms.astra.spi.tool.Sensitivity;
import com.company.hrms.astra.spi.tool.ToolMeta;
import com.company.hrms.astra.spi.tool.ToolSchema;
import com.company.hrms.astra.store.db.DbContentBlobStore;
import com.company.hrms.astra.store.db.DbEventStore;
import com.company.hrms.astra.store.db.DbExtensionCatalog;
import com.company.hrms.astra.store.db.DbMockHrmsSeed;
import com.company.hrms.astra.store.db.DbExtensionCatalog.AgentHeader;
import com.company.hrms.astra.store.db.DbExtensionCatalog.ModelSettings;
import com.company.hrms.astra.store.db.DbExtensionCatalog.Publication;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.context.ApplicationContext;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class HrExtensionRuntimeTest {
    private static final String SELF = "hr-self-service";
    private static final String MANAGER = "hr-manager-copilot";
    private static final String HRBP = "hr-bp-workbench";
    private static final String SESSION = "payroll-session";
    private static final String SKILL = "hr-leave-review";
    private static final Publication PUBLICATION = new Publication("RL000001", "测试热发布");
    private static final Aes256Gcm CIPHER = new Aes256Gcm(new byte[32]);
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-06T12:00:00Z"), ZoneOffset.UTC);

    @Test
    void startsThreeStandardAgentsAndKeepsTheExactHrToolAndSkillRevisions() throws Exception {
        try (var database = new HrTestDatabase(); var index = new HrTestIndex()) {
            var search = index.service();
            try (var first = database.open(search); var cold = database.open(search)) {
                initialize(first);
                var writer = first.getBean(HrExtensionCatalog.class);
                var reader = cold.getBean(HrExtensionCatalog.class);
                var gateway = first.getBean(MockHrmsGateway.class);
                var store = first.getBean(DbExtensionCatalog.class);
                var system = new Publication("system", "模拟上一版预置入口");
                var self = store.enabledAgents().stream().filter(agent -> agent.agentId().equals(SELF))
                        .findFirst().orElseThrow();
                store.refreshInitialAllowedRoles(new AgentHeader(SELF, self.name(), self.description(), List.of("EMPLOYEE")),
                        self.allowedRoles(), system);
                assertThat(reader.availableAgents(gateway.getIdentity("RL000001").orElseThrow().actor()))
                        .extracting(AgentHeader::agentId).containsExactly(HRBP, MANAGER);
                initialize(cold);
                assertThat(writer.availableAgents(gateway.getIdentity("RL000009").orElseThrow().actor()))
                        .extracting(AgentHeader::agentId).containsExactly(SELF);
                assertThat(writer.availableAgents(gateway.getIdentity("RL000003").orElseThrow().actor()))
                        .extracting(AgentHeader::agentId).containsExactly(MANAGER, SELF);
                assertThat(writer.availableAgents(gateway.getIdentity("RL000007").orElseThrow().actor()))
                        .extracting(AgentHeader::agentId).containsExactly(HRBP, SELF);
                assertThat(writer.availableAgents(gateway.getIdentity("RL000001").orElseThrow().actor()))
                        .extracting(AgentHeader::agentId).containsExactly(HRBP, MANAGER, SELF);
                assertThat(toolNames(reader.activeRevision(SELF).orElseThrow())).hasSize(10)
                        .contains("hr_leave_apply", "hr_attendance_correction_apply", "hr_contact_update");
                assertThat(toolNames(reader.activeRevision(MANAGER).orElseThrow())).hasSize(13);
                assertThat(toolNames(reader.activeRevision(HRBP).orElseThrow())).hasSize(13)
                        .contains("hr_onboarding_create", "hr_transfer_apply");

                var runtime = runtime(first, (request, sink) -> { throw new AssertionError("只锁定回合"); });
                start(runtime, "first");
                assertThat(store.publishSkill(new SkillDef(SKILL, "假期核查", "新说明", "新版本 SOP",
                        ActivationMode.ALWAYS), PUBLICATION)).isEqualTo(2);
                assertThat(publishHttp(writer, "第一版", "/lookup")).isEqualTo(1);
                writer.setPluginEnabled("hrms.profile", false, PUBLICATION.rlzyId());
                var header = store.enabledAgents().stream().filter(agent -> agent.agentId().equals(SELF))
                        .findFirst().orElseThrow();
                assertThat(writer.publishAgent(new AgentDraft(header, model("fixture-v2"), "第二版",
                        List.of("hr_my_profile", "hr_payslip", "ext_hr_lookup"), List.of(SKILL)), PUBLICATION))
                        .isEqualTo(2);
                assertThat(publishHttp(writer, "第二版", "/lookup-v2")).isEqualTo(2);

                var resolver = cold.getBean(RevisionPinResolver.class);
                var coldSnapshot = cold.getBean(DbEventStore.class).load(SESSION);
                var pinned = resolver.resolve(SELF, coldSnapshot);
                assertThat(pinned.key().revision()).isEqualTo(1);
                assertThat(pinned.catalog().skills().get(0).revision()).isEqualTo(1);
                assertThat(toolNames(pinned)).contains("hr_my_profile").doesNotContain("ext_hr_lookup");

                var latest = reader.activeRevision(SELF).orElseThrow();
                assertThat(latest.key().revision()).isEqualTo(2);
                assertThat(latest.catalog().skills().get(0).revision()).isEqualTo(2);
                assertThat(toolNames(latest)).containsExactly("hr_payslip", "ext_hr_lookup");
                assertThat(latest.catalog().tools().get(1).definition().schema().description()).isEqualTo("第一版");
                var models = new ArrayList<String>();
                var successor = runtime(cold, (request, sink) -> {
                    models.add(request.model());
                    return new ModelResponse(new ModelMessage.Assistant("查询完成", List.of()),
                            ModelResponse.FinishReason.STOP, null);
                });
                assertThat(successor.respond()).isEqualTo(StepOutcome.TURN_ENDED);
                start(successor, "second");
                assertThat(successor.respond()).isEqualTo(StepOutcome.TURN_ENDED);
                assertThat(models).containsExactly("fixture-v1", "fixture-v2");
                initialize(cold);
                assertThat(reader.activeRevision(SELF).orElseThrow().key().revision()).isEqualTo(2);
                store.activateAgent(SELF, 1, PUBLICATION.rlzyId());
                assertThat(reader.activeRevision(SELF).orElseThrow().key().revision()).isEqualTo(1);
            }
        }
    }

    @Test
    void encryptsTheRealMockPayslipAndKeepsAmountsOutOfTheModelTurn() throws Exception {
        try (var database = new HrTestDatabase(); var index = new HrTestIndex(); var context = database.open(index.service())) {
            initialize(context);
            var calls = new java.util.concurrent.atomic.AtomicInteger();
            var runtime = runtime(context, (request, sink) -> {
                assertThat(request.messages().toString()).doesNotContain("net_pay", "gross_pay", "10728");
                if (calls.getAndIncrement() == 0) {
                    var pay = new ModelToolCall("pay", "hr_payslip", "{\"pay_month\":\"2026-11\"}");
                    return new ModelResponse(new ModelMessage.Assistant("", List.of(pay)), ModelResponse.FinishReason.TOOL_CALLS, null);
                }
                assertThat(request.messages().toString()).contains("请在界面查看");
                return new ModelResponse(new ModelMessage.Assistant("已查询", List.of()), ModelResponse.FinishReason.STOP, null);
            });
            start(runtime, "payslip");
            assertThat(runtime.respond()).isEqualTo(StepOutcome.RUNNING);
            assertThat(runtime.drainTools()).isEqualTo(StepOutcome.RUNNING);
            assertThat(runtime.drainTools()).isEqualTo(StepOutcome.RUNNING);
            assertThat(runtime.checkpoint()).isEqualTo(StepOutcome.RUNNING);
            assertThat(runtime.respond()).isEqualTo(StepOutcome.TURN_ENDED);

            var protectedEvent = runtime.snapshot().events().stream().filter(row -> row.hasEncryptedDetails())
                    .findFirst().orElseThrow();
            assertThat(protectedEvent.event().uiDetails()).isNull();
            assertThat(protectedEvent.event().data().toString()).doesNotContain("net_pay", "gross_pay");
            var aad = SessionRuntime.detailsAad(SESSION, protectedEvent.event().seq());
            var detail = new ObjectMapper().readTree(CIPHER.decrypt(protectedEvent.detailsEnc(), aad));
            assertThat(detail.path("rlzy_id").asText()).isEqualTo("RL000009");
            assertThat(detail.path("net_pay").decimalValue()).isPositive();
        }
    }

    @Test
    void upgradesOnlyUnmodifiedReadOnlyDefaultsAndKeepsTheOriginalRevision() {
        try (var database = new HrTestDatabase(); var index = new HrTestIndex(); var context = database.open(index.service())) {
            var defaults = context.getBean(HrDefaultAgents.class);
            var store = context.getBean(DbExtensionCatalog.class);
            var catalog = context.getBean(HrExtensionCatalog.class);

            defaults.initialize("original-model", false);
            var original = store.agent(SELF, 1).orElseThrow();
            assertThat(catalog.activeRevision(SELF).orElseThrow().catalog().tools())
                    .allSatisfy(tool -> assertThat(tool.definition().meta().readOnly()).isTrue());
            defaults.initialize("unused-model", true);
            assertThat(store.activeAgent(SELF)).contains(original);

            store.saveDraft(DbExtensionCatalog.ConfigType.AGENT, MANAGER, JsonNodeFactory.instance.objectNode()
                    .put("persona", "管理员草稿"), PUBLICATION.rlzyId());
            context.getBean(DbMockHrmsSeed.class).initialize();
            defaults.initialize("unused-model", true);
            defaults.initialize("unused-model", true);

            assertThat(store.agent(SELF, 1)).contains(original);
            var active = catalog.activeRevision(SELF).orElseThrow();
            assertThat(active.key().revision()).isEqualTo(2);
            assertThat(active.model().name()).isEqualTo("original-model");
            assertThat(toolNames(active)).contains("hr_leave_apply", "hr_attendance_correction_apply", "hr_contact_update");
            assertThat(store.agent(SELF, 3)).isEmpty();
            assertThat(store.activeAgent(MANAGER).orElseThrow().revision()).isEqualTo(1);
        }
    }

    private static void initialize(ApplicationContext context) throws Exception {
        var args = new DefaultApplicationArguments();
        context.getBean("mockHrmsSeedRunner", ApplicationRunner.class).run(args);
        context.getBean("hrAgentSeedRunner", ApplicationRunner.class).run(args);
        assertThat(context.containsBean("hrPolicySeedRunner")).isTrue();
    }

    private static int publishHttp(HrExtensionCatalog catalog, String description, String path) {
        var schema = new ToolSchema("ext_hr_lookup", description, JsonNodeFactory.instance.objectNode().put("type", "object"));
        var meta = new ToolMeta(true, false, false, ReplayPolicy.SAFE, Sensitivity.L2, Set.of(), Set.of(),
                DeferLoading.AUTO, ToolMeta.DEFAULT_INVALID_ARGUMENT_LIMIT);
        return catalog.publishHttpTool("查询", schema, meta,
                new HttpToolSpec("GET", path, Map.of(), null, "$", Map.of(), null), PUBLICATION);
    }

    private static ModelSettings model(String name) {
        return new ModelSettings(name, null, null, 8, 32_000, 32_000, false);
    }

    private static List<String> toolNames(AgentRevision revision) {
        return revision.catalog().tools().stream().map(tool -> tool.definition().name()).toList();
    }

    private static SessionRuntime runtime(ApplicationContext context, ModelAdapter model) {
        var gateway = context.getBean(MockHrmsGateway.class);
        var actor = gateway.getIdentity("RL000009").orElseThrow().actor();
        var session = new SessionRuntime.Session(SESSION, SELF, actor, gateway.scopeFor(actor.rlzyId()), ignored -> { });
        return new SessionRuntime(session, new SessionRuntime.Services(context.getBean(DbEventStore.class),
                context.getBean(RevisionPinResolver.class), context.getBean(DbContentBlobStore.class), model, null, gateway,
                request -> Optional.empty(), CIPHER, CLOCK));
    }

    private static void start(SessionRuntime runtime, String command) {
        assertThat(runtime.enqueue(new InboxManager.Command("client", command, InboxManager.Kind.PROMPT, "查询工资条")))
                .isTrue();
        assertThat(runtime.claimInput(InputBoundary.NEXT_TURN)).isTrue();
        assertThat(runtime.checkpoint()).isEqualTo(StepOutcome.RUNNING);
    }
}
