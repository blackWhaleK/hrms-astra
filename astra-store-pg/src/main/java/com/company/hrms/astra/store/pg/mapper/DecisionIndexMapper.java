package com.company.hrms.astra.store.pg.mapper;

import com.company.hrms.astra.ledger.DecisionSnapshot;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** 审批查询投影接口，使用受会话约束的单调修订更新。 */
@Mapper
public interface DecisionIndexMapper {
    int upsert(DecisionSnapshot decision);

    List<ApprovalItem> listApprovals(@Param("rlzyId") String rlzyId, @Param("pending") boolean pending,
                                      @Param("limit") int limit, @Param("offset") int offset);

    int countPending(@Param("rlzyId") String rlzyId);

    Optional<String> approvalSession(@Param("decisionId") String decisionId, @Param("rlzyId") String rlzyId);

    /** 面向组内成员的审批视图，仅映射受控摘要及作答元数据。 */
    record ApprovalItem(String decisionId, String groupId, String agentId, int pinnedAgentRevision, String toolName,
                        String requesterName, String requesterDeptName, String summary, int revision,
                        DecisionSnapshot.Status status, Instant createdAt, Instant expiresAt,
                        String answeredByName, Instant answeredAt, String sessionKey) {
    }
}
