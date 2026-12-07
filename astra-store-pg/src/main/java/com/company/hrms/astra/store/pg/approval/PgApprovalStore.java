package com.company.hrms.astra.store.pg.approval;

import com.company.hrms.astra.core.ApprovalRouter;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.store.pg.mapper.ApprovalMapper;
import com.company.hrms.astra.store.pg.mapper.ApprovalMapper.AuditChange;
import com.company.hrms.astra.store.pg.notify.PgNotifications;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/** 审批管理和运行时路由的 PG 实现，可在多个线程与服务副本间共享。 */
public final class PgApprovalStore implements ApprovalRouter {
    private static final int ASTRA_LOCK_NAMESPACE = 0x41535452;
    private static final int APPROVAL_CONFIGURATION_LOCK = 1;
    private static final String GROUP_TARGET = "approval_group";
    private static final String RULE_TARGET = "approval_rule";
    public static final String MISSING_RESOURCE = "missingApprovalResource";
    public static final String COVERAGE_DETAIL = "missingApprovalCoverage";
    private static final JsonMapper JSON = new JsonMapper();

    private final ApprovalMapper mapper;
    private final TransactionTemplate transactions;
    private final PgNotifications notifications;

    public PgApprovalStore(ApprovalMapper mapper, PlatformTransactionManager manager, PgNotifications notifications) {
        this.mapper = mapper;
        this.notifications = notifications;
        transactions = new TransactionTemplate(manager);
    }

    public List<ApprovalGroup> groups() {
        return List.copyOf(mapper.groups());
    }

    public ApprovalGroup group(String groupId) {
        return requireGroup(groupId);
    }

    public List<ApprovalGroup.Member> members(String groupId) {
        requireGroup(groupId);
        return List.copyOf(mapper.members(groupId));
    }

    public List<ApprovalRule> rules() {
        return List.copyOf(mapper.rules());
    }

    public ApprovalRule rule(String ruleId) {
        return Optional.ofNullable(mapper.rule(ruleId)).orElseThrow(PgApprovalStore::missing);
    }

    public ApprovalGroup saveGroup(ApprovalGroup group, String rlzyId, boolean create) {
        return inConfigurationTransaction(() -> {
            if (create) {
                requireCreated(mapper.insertGroup(group, rlzyId));
            } else {
                requireFound(mapper.updateGroup(group));
                validateCoverage();
            }
            audit(rlzyId, create ? Operation.CREATE : Operation.UPDATE, GROUP_TARGET, group.groupId(),
                    JSON.createObjectNode().put("enabled", group.enabled()));
            notifications.approvalsChanged();
            return group;
        });
    }

    public void deleteGroup(String groupId, String rlzyId) {
        inConfigurationTransaction(() -> {
            var group = requireGroup(groupId);
            if (mapper.groupReferenced(groupId)) {
                // 先评估删除对兜底的影响，再报告仍需解除的外键引用。
                mapper.updateGroup(new ApprovalGroup(groupId, group.name(), group.description(), false));
                validateCoverage();
                throw new AstraException(ErrorCode.E_RELATION, "请先移除引用该审批组的规则");
            }
            requireFound(mapper.deleteGroup(groupId));
            validateCoverage();
            audit(rlzyId, Operation.DELETE, GROUP_TARGET, groupId, JSON.createObjectNode());
            notifications.approvalsChanged();
            return null;
        });
    }

    public ApprovalGroup.Member saveMember(ApprovalGroup.Member member, String rlzyId) {
        return inConfigurationTransaction(() -> {
            requireGroup(member.groupId());
            mapper.saveMember(member, rlzyId);
            audit(rlzyId, Operation.SAVE_MEMBER, GROUP_TARGET, member.groupId(), memberDetail(member.rlzyId()));
            notifications.approvalsChanged();
            return member;
        });
    }

    public void deleteMember(String groupId, String memberRlzyId, String rlzyId) {
        inConfigurationTransaction(() -> {
            requireFound(mapper.deleteMember(groupId, memberRlzyId));
            validateCoverage();
            audit(rlzyId, Operation.REMOVE_MEMBER, GROUP_TARGET, groupId, memberDetail(memberRlzyId));
            notifications.approvalsChanged();
            return null;
        });
    }

    public ApprovalRule saveRule(ApprovalRule rule, String rlzyId, boolean create) {
        return inConfigurationTransaction(() -> {
            requireGroup(rule.groupId());
            if (create) {
                requireCreated(mapper.insertRule(rule, rlzyId));
            } else {
                requireFound(mapper.updateRule(rule, rlzyId));
                validateCoverage();
            }
            audit(rlzyId, create ? Operation.CREATE : Operation.UPDATE, RULE_TARGET, rule.ruleId(), JSON.valueToTree(rule));
            return rule;
        });
    }

    public void deleteRule(String ruleId, String rlzyId) {
        inConfigurationTransaction(() -> {
            requireFound(mapper.deleteRule(ruleId));
            validateCoverage();
            audit(rlzyId, Operation.DELETE, RULE_TARGET, ruleId, JSON.createObjectNode());
            return null;
        });
    }

    public void initializeDefaults(ApprovalGroup group, List<ApprovalGroup.Member> members, List<ApprovalRule> rules,
                                   String rlzyId) {
        inConfigurationTransaction(() -> {
            if (mapper.seedRecorded(GROUP_TARGET, group.groupId(), Operation.SEED.name())
                    || mapper.insertGroup(group, rlzyId) == 0) {
                return null;
            }
            members.forEach(member -> mapper.saveMember(member, rlzyId));
            rules.forEach(rule -> mapper.insertRule(rule, rlzyId));
            audit(rlzyId, Operation.SEED, GROUP_TARGET, group.groupId(), JSON.createObjectNode());
            notifications.approvalsChanged();
            return null;
        });
    }

    /** 检查准备绑定至 Agent 的写工具，支持 Agent 尚未创建的初始化顺序。 */
    public boolean hasAgentFallback(String agentId, String toolName) {
        return mapper.hasAgentFallback(agentId, toolName);
    }

    /** 在启动种子完成后，使用与写入相同的事务锁检查最终配置。 */
    public void verifyConfiguration() {
        inConfigurationTransaction(() -> {
            validateCoverage();
            return null;
        });
    }

    /** 在生效指针或开关变更后、提交前检查两个层次的兜底覆盖。 */
    public <T> T changeExtension(Supplier<T> operation) {
        return inConfigurationTransaction(() -> {
            T result = operation.get();
            validateCoverage();
            return result;
        });
    }

    @Override
    public Optional<Route> route(Request request) {
        var match = new ApprovalRule.Match(request.agentId(), request.toolName(), request.actor().deptId());
        return Optional.ofNullable(mapper.route(match)).map(hit ->
                new Route(hit.groupId(), Set.copyOf(hit.memberRlzyIds()), Duration.ofHours(hit.expiresInHours()),
                        hit.forbidSelfApproval()));
    }

    @Override
    public boolean isCurrentMember(String groupId, String rlzyId) {
        return mapper.isCurrentMember(groupId, rlzyId);
    }

    /** 所有审批与扩展配置写入共享事务锁，防止跨副本的变更合并后丢失覆盖。 */
    public <T> T inConfigurationTransaction(Supplier<T> operation) {
        return transactions.execute(status -> {
            mapper.lockConfiguration(ASTRA_LOCK_NAMESPACE, APPROVAL_CONFIGURATION_LOCK);
            return operation.get();
        });
    }

    private void validateCoverage() {
        var gaps = mapper.missingCoverage();
        if (!gaps.isEmpty()) {
            throw new AstraException(ErrorCode.E_RELATION, "外部写工具缺少审批兜底规则 " + gaps,
                    Map.of(COVERAGE_DETAIL, List.copyOf(gaps)));
        }
    }

    private ApprovalGroup requireGroup(String groupId) {
        return Optional.ofNullable(mapper.group(groupId)).orElseThrow(PgApprovalStore::missing);
    }

    private static void requireCreated(int affected) {
        if (affected != 1) {
            throw new AstraException(ErrorCode.E_RELATION, "审批配置标识已存在");
        }
    }

    private static void requireFound(int affected) {
        if (affected != 1) {
            throw missing();
        }
    }

    private static AstraException missing() {
        return new AstraException(ErrorCode.E_RELATION, "审批组、成员或规则不存在", Map.of(MISSING_RESOURCE, true));
    }

    private void audit(String rlzyId, Operation action, String targetType, String targetId, JsonNode detail) {
        mapper.audit(new AuditChange(rlzyId, action.name(), targetType, targetId, detail));
    }

    private static JsonNode memberDetail(String rlzyId) {
        return JSON.createObjectNode().put("rlzy_id", rlzyId);
    }

    /** 缺少审批兜底的工具，空 Agent 标识表示扩展目录层。 */
    public record CoverageGap(String toolName, String agentId) {
    }

    private enum Operation { CREATE, UPDATE, DELETE, SAVE_MEMBER, REMOVE_MEMBER, SEED }
}
