package com.company.hrms.astra.store.pg.mapper;

import com.company.hrms.astra.store.pg.approval.ApprovalGroup;
import com.company.hrms.astra.store.pg.approval.ApprovalRule;
import com.company.hrms.astra.store.pg.approval.PgApprovalStore.CoverageGap;
import com.fasterxml.jackson.databind.JsonNode;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/** 审批配置、路由快照和审计表的 PostgreSQL 映射。 */
@Mapper
public interface ApprovalMapper {
    boolean lockConfiguration(@Param("namespace") int namespace, @Param("key") int key);

    List<ApprovalGroup> groups();

    ApprovalGroup group(String groupId);

    int insertGroup(@Param("group") ApprovalGroup group, @Param("rlzyId") String rlzyId);

    int updateGroup(ApprovalGroup group);

    int deleteGroup(String groupId);

    List<ApprovalGroup.Member> members(String groupId);

    void saveMember(@Param("member") ApprovalGroup.Member member, @Param("rlzyId") String rlzyId);

    int deleteMember(@Param("groupId") String groupId, @Param("memberRlzyId") String memberRlzyId);

    List<ApprovalRule> rules();

    ApprovalRule rule(String ruleId);

    boolean groupReferenced(String groupId);

    int insertRule(@Param("rule") ApprovalRule rule, @Param("rlzyId") String rlzyId);

    int updateRule(@Param("rule") ApprovalRule rule, @Param("rlzyId") String rlzyId);

    int deleteRule(String ruleId);

    RouteRow route(ApprovalRule.Match match);

    boolean isCurrentMember(@Param("groupId") String groupId, @Param("rlzyId") String rlzyId);

    List<CoverageGap> missingCoverage();

    boolean hasAgentFallback(@Param("agentId") String agentId, @Param("toolName") String toolName);

    boolean seedRecorded(@Param("targetType") String targetType, @Param("targetId") String targetId,
                         @Param("action") String action);

    void audit(AuditChange change);

    /** 单次查询返回的规则与成员快照，避免配置并发修改时读取混合版本。 */
    record RouteRow(String groupId, int expiresInHours, boolean forbidSelfApproval, List<String> memberRlzyIds) {
    }

    /** 已验证的配置变更和操作者，由同一事务写入审计日志。 */
    record AuditChange(String rlzyId, String action, String targetType, String targetId, JsonNode detail) {
    }
}
