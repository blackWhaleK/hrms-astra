package com.company.hrms.astra.store.db.approval;

import com.company.hrms.astra.core.ApprovalRouter;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.spi.tool.ToolMeta.EffectKind;
import com.company.hrms.astra.store.db.DbMcpCatalog;
import com.company.hrms.astra.store.db.mapper.ApprovalMapper.AuditChange;
import com.company.hrms.astra.store.db.mapper.ApprovalMapper;
import com.company.hrms.astra.store.db.notify.DbNotifications;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/** 审批管理和运行时路由的 GaussDB 实现，可在多个线程与服务副本间共享。 */
public final class DbApprovalStore implements ApprovalRouter {
    private static final String GROUP_TARGET = "approval_group";
    private static final String RULE_TARGET = "approval_rule";
    public static final String MISSING_RESOURCE = "missingApprovalResource";
    public static final String BLOCKED_TOOLS = "blockedTools";
    public static final String COVERAGE_DETAIL = "missingApprovalCoverage";
    private static final JsonMapper JSON = new JsonMapper();

    private final ApprovalMapper mapper;
    private final TransactionTemplate transactions;
    private final DbNotifications notifications;

    public DbApprovalStore(ApprovalMapper mapper, PlatformTransactionManager manager,
                           DbNotifications notifications) {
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
        return Optional.ofNullable(mapper.rule(ruleId)).orElseThrow(DbApprovalStore::missing);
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
            requireGroup(groupId);
            if (mapper.groupReferenced(groupId)) {
                throw new AstraException(ErrorCode.E_RELATION, "审批组仍有待办，不能删除");
            }
            // 锁内先删除规则和成员。若覆盖校验失败，主表、子表和审计一起回滚。
            mapper.deleteGroupRules(groupId);
            mapper.deleteMembers(groupId);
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
            if (mapper.updateMember(member) == 0) {
                mapper.saveMember(member, rlzyId);
            }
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
        var rows = mapper.route(match);
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        var hit = rows.get(0);
        var members = rows.stream().map(ApprovalMapper.RouteRow::rlzyId).toList();
        return Optional.of(new Route(hit.groupId(), Set.copyOf(members), Duration.ofHours(hit.expiresInHours()),
                hit.forbidSelfApproval()));
    }

    @Override
    public boolean isCurrentMember(String groupId, String rlzyId) {
        return mapper.isCurrentMember(groupId, rlzyId);
    }

    /** 所有审批与扩展配置写入共享事务锁，防止跨副本的变更合并后丢失覆盖。 */
    public <T> T inConfigurationTransaction(Supplier<T> operation) {
        return transactions.execute(status -> {
            mapper.lockConfiguration();
            return operation.get();
        });
    }

    private void validateCoverage() {
        var gaps = new LinkedHashSet<CoverageGap>();
        // 底层停用会暂停 MCP 披露，但 Web 对话仍可使用生效修订的冻结绑定，必须保留场景兜底。
        for (var agent : mapper.agentBindings()) {
            for (var tool : agent.spec()) {
                String name = tool.path("name").asText();
                if (outward(tool.path("meta")) && !mapper.hasAgentFallback(agent.id(), name)) {
                    gaps.add(new CoverageGap(name, agent.id()));
                }
            }
        }
        for (var tool : mapper.toolBindings()) {
            if (outward(tool.spec()) && !mapper.hasCatalogFallback(tool.id())) {
                gaps.add(new CoverageGap(tool.id(), null));
            }
        }
        requireCoverage(gaps);
    }

    /** 生效指针切换时只核对绑定的副作用等级，旧快照未声明该字段时只可能是 NONE 或 OUTWARD。 */
    public void requireExposedRevision(String agentId) {
        var binding = mapper.exposedBinding(agentId);
        if (binding == null) {
            return;
        }
        var blocked = new ArrayList<String>();
        for (var tool : binding.spec()) {
            String kind = tool.path("meta").path("effectKind").asText();
            if (EffectKind.LOCAL.name().equals(kind) || EffectKind.INTERACTIVE.name().equals(kind)) {
                blocked.add(tool.path("name").asText());
            }
        }
        requireStateless(agentId, List.copyOf(blocked));
    }

    /** 双向保护配置，停用插件不改变场景冻结的绑定关系。 */
    public void requireStateless(DbMcpCatalog.Scene scene) {
        requireStateless(scene.agentId(), scene.blockedTools());
    }

    private static void requireStateless(String agentId, List<String> blocked) {
        if (!blocked.isEmpty()) {
            throw new AstraException(ErrorCode.E_RELATION, "场景包含无状态 MCP 不支持的工具",
                    Map.of(BLOCKED_TOOLS, blocked, "agentId", agentId));
        }
    }

    /** 开启场景时在配置锁内检查全部绑定，包含暂时停用的写工具。 */
    public void requireExposureCoverage(DbMcpCatalog.Scene scene) {
        requireStateless(scene);
        var gaps = new LinkedHashSet<CoverageGap>();
        for (var tool : scene.tools()) {
            if (!tool.covered()) {
                gaps.add(new CoverageGap(tool.toolName(), scene.agentId()));
            }
        }
        requireCoverage(gaps);
    }

    private static void requireCoverage(Set<CoverageGap> gaps) {
        if (!gaps.isEmpty()) {
            throw new AstraException(ErrorCode.E_RELATION, "外部写工具缺少审批兜底规则 " + gaps,
                    Map.of(COVERAGE_DETAIL, List.copyOf(gaps)));
        }
    }

    private static boolean outward(JsonNode meta) {
        return meta.path("outward").asBoolean() && !meta.path("readOnly").asBoolean();
    }

    private ApprovalGroup requireGroup(String groupId) {
        return Optional.ofNullable(mapper.group(groupId)).orElseThrow(DbApprovalStore::missing);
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
