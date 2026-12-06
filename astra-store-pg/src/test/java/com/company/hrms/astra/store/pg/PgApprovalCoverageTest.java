package com.company.hrms.astra.store.pg;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.store.pg.PgExtensionCatalog.AgentHeader;
import com.company.hrms.astra.store.pg.PgExtensionCatalog.AgentSpec;
import com.company.hrms.astra.store.pg.PgExtensionCatalog.ModelSettings;
import com.company.hrms.astra.store.pg.PgExtensionCatalog.Publication;
import com.company.hrms.astra.store.pg.PgExtensionCatalog.ToolSpec;
import com.company.hrms.astra.store.pg.approval.ApprovalGroup;
import com.company.hrms.astra.store.pg.approval.ApprovalRule;
import com.company.hrms.astra.store.pg.approval.PgApprovalStore;
import com.company.hrms.astra.store.pg.approval.PgApprovalStore.CodeTool;
import com.company.hrms.astra.store.pg.approval.PgApprovalStore.CoverageGap;
import com.company.hrms.astra.store.pg.mapper.ApprovalMapper;
import com.company.hrms.astra.store.pg.mapper.ExtensionCatalogMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PgApprovalCoverageTest {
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
        try (var database = new PgTestDatabase(); var context = database.startStoreContext()) {
            var catalog = context.getBean(PgExtensionCatalog.class);
            var store = context.getBean(PgApprovalStore.class);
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
    void validatesEnabledCodePluginsAndPreservesMockOverridesWhenSeedingAgain() {
        try (var database = new PgTestDatabase(); var context = database.startStoreContext()) {
            var uncovered = new PgApprovalStore(context.getBean(ApprovalMapper.class),
                    context.getBean(PlatformTransactionManager.class),
                    () -> List.of(new CodeTool("hrms.attendance", "hr_leave_apply")));
            assertGap(uncovered::verifyConfiguration, new CoverageGap("hr_leave_apply", null));
            database.mockSeed().initialize();
            uncovered.verifyConfiguration();
            var group = uncovered.groups().get(0);
            assertThat(uncovered.members(group.groupId())).extracting(ApprovalGroup.Member::rlzyId)
                    .containsExactly("RL000001", "RL000007");
            assertThat(uncovered.rules()).hasSize(5);

            var catalog = new PgExtensionCatalog(context.getBean(ExtensionCatalogMapper.class),
                    context.getBean(PlatformTransactionManager.class), uncovered);
            catalog.setPluginEnabled("hrms.attendance", false, ADMIN);
            uncovered.deleteMember(group.groupId(), "RL000007", ADMIN);
            uncovered.deleteRule("mock-hr_leave_apply", ADMIN);
            assertGap(() -> catalog.setPluginEnabled("hrms.attendance", true, ADMIN), new CoverageGap("hr_leave_apply", null));
            assertThat(catalog.pluginEnabled("hrms.attendance")).isFalse();

            database.mockSeed().initialize();
            assertThat(uncovered.members(group.groupId())).extracting(ApprovalGroup.Member::rlzyId)
                    .containsExactly("RL000001");
            assertThat(uncovered.rules()).hasSize(4);
        }
    }

    @Test
    void serializesConcurrentChangesThatWouldTogetherRemoveTheLastFallback() {
        try (var database = new PgTestDatabase(); var first = database.startStoreContext(); var second = database.startStoreContext()) {
            var approvals = first.getBean(PgApprovalStore.class);
            var other = second.getBean(PgApprovalStore.class);
            addGroup(approvals, GROUP);
            addGroup(approvals, "backup");
            approvals.saveRule(rule("primary", null, TOOL, null, GROUP), ADMIN, true);
            approvals.saveRule(rule("backup", null, TOOL, null, "backup"), ADMIN, true);
            first.getBean(PgExtensionCatalog.class).publishTool(tool(false), PUBLICATION);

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
        try (var database = new PgTestDatabase()) {
            try (var empty = application(database).run("--astra.hrms.mode=http")) {
                var approvals = empty.getBean(PgApprovalStore.class);
                assertThat(approvals.groups()).isEmpty();
                var catalog = empty.getBean(PgExtensionCatalog.class);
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

    private static SpringApplicationBuilder application(PgTestDatabase database) {
        return new SpringApplicationBuilder(PgTestDatabase.TestApplication.class).web(WebApplicationType.NONE)
                .initializers(context -> ((GenericApplicationContext) context)
                        .registerBean(PGSimpleDataSource.class, database::dataSource));
    }

    private static boolean tryDelete(PgApprovalStore store, String rule) {
        try {
            store.deleteRule(rule, ADMIN);
            return true;
        } catch (AstraException failure) {
            assertThat(failure.detail()).containsEntry(PgApprovalStore.COVERAGE_DETAIL, List.of(new CoverageGap(TOOL, null)));
            return false;
        }
    }

    private static void assertGap(Runnable operation, CoverageGap... gaps) {
        assertThatExceptionOfType(AstraException.class).isThrownBy(operation::run)
                .satisfies(failure -> assertThat(failure.detail())
                        .containsEntry(PgApprovalStore.COVERAGE_DETAIL, List.of(gaps)));
    }

    private static void addGroup(PgApprovalStore store, String group) {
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
            snapshots.addObject().put("name", name).set("meta", metadata(false));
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
