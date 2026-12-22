package com.company.hrms.astra.store.db;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.store.db.DbExtensionCatalog.AgentHeader;
import com.company.hrms.astra.store.db.DbExtensionCatalog.AgentSpec;
import com.company.hrms.astra.store.db.DbExtensionCatalog.ModelSettings;
import com.company.hrms.astra.store.db.DbExtensionCatalog.Publication;
import com.company.hrms.astra.store.db.DbExtensionCatalog.ToolSpec;
import com.company.hrms.astra.store.db.approval.ApprovalGroup;
import com.company.hrms.astra.store.db.approval.ApprovalRule;
import com.company.hrms.astra.store.db.approval.DbApprovalStore;
import com.company.hrms.astra.store.db.approval.DbApprovalStore.CoverageGap;
import com.company.hrms.astra.store.db.mapper.McpMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.support.GenericApplicationContext;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DbApprovalCoverageTest {
    private static final String ADMIN = "RL000001";
    private static final String TOOL = "ext_hr_apply";
    private static final String GROUP = "approvers";
    private static final String AGENT = "agent-a";
    private static final String OTHER = "agent-b";
    private static final Publication PUBLICATION = new Publication(ADMIN, "test publication");
    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;
    private static final String HASH = "a".repeat(64);

    @Test
    void usesExistingAgentRuleForCatalogAndRequiresSeparateCoverageForOtherAgent() {
        try (var database = new DbTestDatabase(); var context = database.startStoreContext()) {
            var catalog = context.getBean(DbExtensionCatalog.class);
            var store = context.getBean(DbApprovalStore.class);
            addGroup(store, GROUP);
            store.saveRule(rule("missing-agent", "agent-missing", TOOL, null, GROUP), ADMIN, true);
            store.saveRule(rule("department-only", null, TOOL, "dept", GROUP), ADMIN, true);
            assertGap(() -> catalog.publishTool(tool(false), PUBLICATION), new CoverageGap(TOOL, null));
            assertThat(catalog.tool(TOOL, 1)).isEmpty();

            catalog.publishAgent(agent(AGENT), spec(null), PUBLICATION);
            catalog.publishAgent(agent(OTHER), spec(null), PUBLICATION);
            store.saveRule(rule("target-agent", AGENT, TOOL, null, GROUP), ADMIN, true);
            catalog.publishTool(tool(false), PUBLICATION);
            assertGap(() -> catalog.publishAgent(agent(OTHER), spec(TOOL), PUBLICATION), new CoverageGap(TOOL, OTHER));
            catalog.publishAgent(agent(AGENT), spec(TOOL), PUBLICATION);

            assertGap(() -> store.deleteMember(GROUP, "approver", ADMIN),
                    new CoverageGap(TOOL, AGENT), new CoverageGap(TOOL, null));
            assertGap(() -> store.saveGroup(new ApprovalGroup(GROUP, GROUP, null, false), ADMIN, false),
                    new CoverageGap(TOOL, AGENT), new CoverageGap(TOOL, null));
            assertGap(() -> store.deleteGroup(GROUP, ADMIN), new CoverageGap(TOOL, AGENT), new CoverageGap(TOOL, null));
            assertGap(() -> catalog.setAgentEnabled(AGENT, false, ADMIN), new CoverageGap(TOOL, null));

            catalog.setToolEnabled(TOOL, false, ADMIN);
            assertGap(() -> store.deleteRule("target-agent", ADMIN), new CoverageGap(TOOL, AGENT));
            catalog.activateAgent(AGENT, 1, ADMIN);
            store.deleteRule("target-agent", ADMIN);
            assertGap(() -> catalog.setToolEnabled(TOOL, true, ADMIN), new CoverageGap(TOOL, null));
            assertGap(() -> catalog.activateAgent(AGENT, 2, ADMIN), new CoverageGap(TOOL, AGENT));
            catalog.publishTool(tool(true), PUBLICATION);
            catalog.setToolEnabled(TOOL, true, ADMIN);
            assertGap(() -> catalog.activateTool(TOOL, 1, ADMIN), new CoverageGap(TOOL, null));
            assertThat(catalog.activeTool(TOOL).orElseThrow().revision()).isEqualTo(2);
        }
    }

    @Test
    void validatesCodeToolsOnlyWhenAnEnabledAgentBindsThemAndPreservesMockOverrides() {
        try (var database = new DbTestDatabase(); var context = database.startStoreContext()) {
            var approval = context.getBean(DbApprovalStore.class);
            var catalog = context.getBean(DbExtensionCatalog.class);
            String tool = "hr_leave_apply";
            catalog.setPluginEnabled("hrms.attendance", true, ADMIN);
            approval.verifyConfiguration();
            assertGap(() -> catalog.publishAgent(agent(AGENT), spec(tool), PUBLICATION), new CoverageGap(tool, AGENT));

            database.mockSeed().initialize();
            catalog.publishAgent(agent(AGENT), spec(tool), PUBLICATION);
            var group = approval.groups().get(0);
            assertThat(approval.members(group.groupId())).extracting(ApprovalGroup.Member::rlzyId)
                    .containsExactly("RL000001", "RL000007");
            assertThat(approval.rules()).hasSize(5);
            catalog.setPluginEnabled("hrms.attendance", false, ADMIN);
            assertGap(() -> approval.deleteRule("mock-hr_leave_apply", ADMIN), new CoverageGap(tool, AGENT));
            catalog.setAgentEnabled(AGENT, false, ADMIN);
            approval.deleteMember(group.groupId(), "RL000007", ADMIN);
            approval.deleteRule("mock-hr_leave_apply", ADMIN);

            database.mockSeed().initialize();
            assertThat(approval.members(group.groupId())).extracting(ApprovalGroup.Member::rlzyId)
                    .containsExactly("RL000001");
            assertThat(approval.rules()).hasSize(4);
            assertGap(() -> catalog.setAgentEnabled(AGENT, true, ADMIN), new CoverageGap(tool, AGENT));
        }
    }

    @Test
    void validatesExposedSceneOnPublicationAndReactivationUnderTheConfigurationLock() {
        try (var database = new DbTestDatabase(); var context = database.startStoreContext()) {
            var catalog = context.getBean(DbExtensionCatalog.class);
            var approvals = context.getBean(DbApprovalStore.class);
            var mapper = context.getBean(McpMapper.class);
            var gap = new CoverageGap("hr_leave_apply", AGENT);
            addGroup(approvals, GROUP);
            catalog.publishAgent(agent(AGENT), spec(null), PUBLICATION);
            catalog.inApprovalConfigurationTransaction(() -> {
                mapper.insertExposure(new McpMapper.Exposure(AGENT, true, ADMIN));
                return null;
            });
            var write = spec(gap.toolName());
            assertGap(() -> catalog.publishAgent(agent(AGENT), write, PUBLICATION), gap);
            assertThat(catalog.activeAgent(AGENT).orElseThrow().revision()).isOne();
            var fallback = rule("scene", AGENT, gap.toolName(), null, GROUP);
            approvals.saveRule(fallback, ADMIN, true);
            catalog.publishAgent(agent(AGENT), write, PUBLICATION);
            assertGap(() -> approvals.deleteGroup(GROUP, ADMIN), gap);
            assertGap(() -> approvals.deleteRule("scene", ADMIN), gap);
            catalog.setAgentEnabled(AGENT, false, ADMIN);
            approvals.deleteRule("scene", ADMIN);
            assertGap(() -> catalog.setAgentEnabled(AGENT, true, ADMIN), gap);
            assertThat(mapper.scenes(AGENT).get(0).exposed()).isTrue();
        }
    }

    @Test
    void serializesConcurrentChangesThatWouldTogetherRemoveTheLastFallback() {
        try (var database = new DbTestDatabase(); var first = database.startStoreContext(); var second = database.startStoreContext()) {
            var approvals = first.getBean(DbApprovalStore.class);
            var other = second.getBean(DbApprovalStore.class);
            addGroup(approvals, GROUP);
            addGroup(approvals, "backup");
            approvals.saveRule(rule("primary", null, TOOL, null, GROUP), ADMIN, true);
            approvals.saveRule(rule("backup", null, TOOL, null, "backup"), ADMIN, true);
            first.getBean(DbExtensionCatalog.class).publishTool(tool(false), PUBLICATION);

            var removePrimary = CompletableFuture.supplyAsync(() -> tryDelete(approvals, "primary"));
            var removeBackup = CompletableFuture.supplyAsync(() -> tryDelete(other, "backup"));
            assertThat(List.of(removePrimary.join(), removeBackup.join())).containsExactlyInAnyOrder(true, false);
            assertThat(approvals.rules()).hasSize(1);
            assertThat(database.jdbc().sql("SELECT COUNT(*) FROM audit_logs WHERE action = 'DELETE'")
                    .query(Long.class).single()).isEqualTo(1);
        }
    }

    @Test
    void bootAllowsEmptyNonMockSchemaButFailsWhenPersistedWritesHaveNoFallback() {
        try (var database = new DbTestDatabase()) {
            try (var empty = application(database).run("--astra.hrms.mode=http")) {
                var approvals = empty.getBean(DbApprovalStore.class);
                assertThat(approvals.groups()).isEmpty();
                var catalog = empty.getBean(DbExtensionCatalog.class);
                addGroup(approvals, GROUP);
                approvals.saveRule(rule("primary", null, TOOL, null, GROUP), ADMIN, true);
                catalog.publishTool(tool(false), PUBLICATION);
                catalog.publishAgent(agent(AGENT), spec(TOOL), PUBLICATION);
            }
            database.jdbc().sql("DELETE FROM approval_rules WHERE rule_id = 'primary'").update();
            assertThatThrownBy(() -> {
                try (var unexpected = application(database).run("--astra.hrms.mode=http")) {
                    assertThat(unexpected.isActive()).isTrue();
                }
            }).isInstanceOf(AstraException.class).hasMessageContaining(TOOL).hasMessageContaining(AGENT);
        }
    }

    private static SpringApplicationBuilder application(DbTestDatabase database) {
        return new SpringApplicationBuilder(DbTestDatabase.TestApplication.class).web(WebApplicationType.NONE)
                .initializers(context -> ((GenericApplicationContext) context)
                        .registerBean(DriverManagerDataSource.class, database::dataSource));
    }

    private static boolean tryDelete(DbApprovalStore store, String rule) {
        try {
            store.deleteRule(rule, ADMIN);
            return true;
        } catch (AstraException failure) {
            assertThat(failure.detail()).containsEntry(DbApprovalStore.COVERAGE_DETAIL, List.of(new CoverageGap(TOOL, null)));
            return false;
        }
    }

    private static void assertGap(Runnable operation, CoverageGap... gaps) {
        assertThatExceptionOfType(AstraException.class).isThrownBy(operation::run)
                .satisfies(failure -> assertThat(failure.detail())
                        .containsEntry(DbApprovalStore.COVERAGE_DETAIL, List.of(gaps)));
    }

    private static void addGroup(DbApprovalStore store, String group) {
        store.saveGroup(new ApprovalGroup(group, group, null, true), ADMIN, true);
        store.saveMember(new ApprovalGroup.Member(group, "approver", "approver", null), ADMIN);
    }

    private static ApprovalRule rule(String id, String agent, String tool, String dept, String group) {
        return new ApprovalRule(id, agent, tool, dept, group, 100, 24, true, true);
    }

    private static AgentHeader agent(String id) {
        return new AgentHeader(id, id, null, List.of("ADMIN"));
    }

    private static AgentSpec spec(String name) {
        var snapshots = JSON.arrayNode();
        if (name != null) {
            String source = TOOL.equals(name) ? "DECLARATIVE" : "hrms.attendance";
            snapshots.addObject().put("name", name).put("source", source).set("meta", metadata(false));
        }
        return new AgentSpec(new ModelSettings("test", null, null, 8, 32_000, 32_000, false),
                "test", HASH, JSON.arrayNode(), snapshots, HASH);
    }

    private static ToolSpec tool(boolean readOnly) {
        return new ToolSpec(TOOL, TOOL, "test", JSON.objectNode().put("type", "object"), metadata(readOnly),
                JSON.objectNode().put("method", "POST").put("pathTemplate", "/apply"), HASH);
    }

    private static ObjectNode metadata(boolean readOnly) {
        return JSON.objectNode().put("readOnly", readOnly).put("outward", !readOnly)
                .put("sensitivity", "L2").put("destructive", false);
    }
}
