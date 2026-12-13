package com.company.hrms.astra.store.db;

import com.company.hrms.astra.core.ApprovalRouter;
import com.company.hrms.astra.ledger.DecisionSnapshot;
import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.store.db.approval.ApprovalGroup;
import com.company.hrms.astra.store.db.approval.ApprovalRule;
import com.company.hrms.astra.store.db.approval.DbApprovalStore;
import com.company.hrms.astra.store.db.mapper.DecisionIndexMapper;
import com.company.hrms.astra.store.db.mapper.ReconciliationMapper;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class DbApprovalStoreTest {
    private static final String ADMIN = "RL000001";
    private static final String TOOL = "hr_leave_apply";

    @Test
    void emptyQueuesCanBeReadWithTheOrderedResultHandler() {
        try (var database = new DbTestDatabase(); var context = database.startStoreContext()) {
            var decisions = context.getBean(DecisionIndexMapper.class);
            assertThat(decisions.countPending(ADMIN)).isZero();
            assertThat(decisions.listApprovals(ADMIN, true, 10, 0)).isEmpty();
            assertThat(decisions.approvalSession("missing", ADMIN)).isEmpty();
            assertThat(context.getBean(ReconciliationMapper.class).list(true, 10, 0)).isEmpty();
        }
    }

    @Test
    void routesUsingSpecificityPriorityAndStableIdWithFallbackToUsableGroups() {
        try (var database = new DbTestDatabase(); var context = database.startStoreContext()) {
            var store = context.getBean(DbApprovalStore.class);
            addGroup(store, "fallback", true, true);
            addGroup(store, "department", true, true);
            addGroup(store, "lower", true, true);
            addGroup(store, "disabled", false, true);
            addGroup(store, "empty", true, false);

            store.saveRule(rule("global", null, null, null, "fallback", 1, true), ADMIN, true);
            store.saveRule(rule("b", "agent", null, "dept", "lower", 30, true), ADMIN, true);
            store.saveRule(rule("a", null, TOOL, "dept", "department", 30, true), ADMIN, true);
            store.saveRule(rule("first-priority", null, TOOL, "dept", "lower", 29, true), ADMIN, true);
            store.saveRule(rule("disabled-group", "agent", TOOL, "dept", "disabled", 1, true), ADMIN, true);
            store.saveRule(rule("empty-group", "agent", TOOL, "dept", "empty", 1, true), ADMIN, true);
            store.saveRule(rule("disabled-rule", "agent", TOOL, "dept", "fallback", 1, false), ADMIN, true);

            assertThat(store.route(request("dept")).orElseThrow().groupId()).isEqualTo("lower");
            store.deleteRule("first-priority", ADMIN);
            assertThat(store.route(request("dept"))).contains(new ApprovalRouter.Route("department",
                    Set.of("department-member"), Duration.ofHours(24), true));
            assertThat(store.route(request(null)).orElseThrow().groupId()).isEqualTo("fallback");
            assertThat(store.rules()).contains(rule("global", null, null, null, "fallback", 1, true));
            assertThat(store.members("department")).extracting(ApprovalGroup.Member::name).containsExactly("approver");
        }
    }

    @Test
    void removesRulesAndMembersBeforeDeletingGroupAndRestoresEmptyDescription() {
        try (var database = new DbTestDatabase(); var context = database.startStoreContext()) {
            var store = context.getBean(DbApprovalStore.class);
            addGroup(store, "temporary", true, true);
            assertThat(store.group("temporary").description()).isEmpty();
            store.saveRule(rule("temporary-rule", null, TOOL, null, "temporary", 1, true), ADMIN, true);
            store.deleteGroup("temporary", ADMIN);
            assertThat(store.groups()).isEmpty();
            assertThat(store.rules()).isEmpty();
            assertThat(database.jdbc().sql("SELECT COUNT(*) FROM approval_group_members")
                    .query(Integer.class).single()).isZero();
        }
    }

    @Test
    void writesAuditAtomicallyAndRejectsNonPositiveExpiry() {
        try (var database = new DbTestDatabase(); var context = database.startStoreContext()) {
            var store = context.getBean(DbApprovalStore.class);
            addGroup(store, "group", true, true);
            assertThatExceptionOfType(AstraException.class)
                    .isThrownBy(() -> new ApprovalRule("bad", null, TOOL, null, "group", 100, 0, true, true));
            assertThatExceptionOfType(AstraException.class).isThrownBy(() -> store.inConfigurationTransaction(() -> {
                store.deleteMember("group", "group-member", ADMIN);
                throw new AstraException(ErrorCode.E_RELATION, "rollback");
            }));
            assertThat(store.members("group")).hasSize(1);
            assertThat(database.jdbc().sql("SELECT COUNT(*) FROM audit_logs").query(Long.class).single()).isEqualTo(2);
        }
    }

    private static void addGroup(DbApprovalStore store, String groupId, boolean enabled, boolean withMember) {
        store.saveGroup(new ApprovalGroup(groupId, groupId, null, enabled), ADMIN, true);
        if (withMember) {
            store.saveMember(new ApprovalGroup.Member(groupId, groupId + "-member", "approver", null), ADMIN);
        }
    }

    private static ApprovalRule rule(String id, String agent, String tool, String dept, String group, int priority,
                                     boolean enabled) {
        return new ApprovalRule(id, agent, tool, dept, group, priority, 24, true, enabled);
    }

    private static ApprovalRouter.Request request(String dept) {
        return new ApprovalRouter.Request(DecisionSnapshot.Kind.TOOL_APPROVAL,
                new Actor("requester", "requester", dept, null, List.of("EMPLOYEE")), "agent", TOOL);
    }
}
