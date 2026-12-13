package com.company.hrms.astra.store.db.mapper;

import com.company.hrms.astra.ledger.DecisionSnapshot;
import com.fasterxml.jackson.databind.JsonNode;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.session.ResultHandler;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** 审批查询投影接口，使用受会话约束的单调修订更新。 */
@Mapper
public interface DecisionIndexMapper {
    int insert(DecisionSnapshot decision);

    int advance(DecisionSnapshot decision);

    void candidates(@Param("rlzyId") String rlzyId, @Param("pending") Boolean pending,
                    @Param("decisionId") String decisionId, ResultHandler<Candidate> handler);

    default List<ApprovalItem> listApprovals(String rlzyId, boolean pending, int limit, int offset) {
        // 当前组成员由 SQL 限制，冻结资格须在分页之前核验，后加入的人员不能看到历史申请。
        var page = new DecisionPage<Candidate>(row -> row.eligible(rlzyId), limit, offset);
        candidates(rlzyId, pending, null, page);
        return page.rows().stream().map(Candidate::item).toList();
    }

    default int countPending(String rlzyId) {
        var counter = DecisionPage.<Candidate>counter(row -> row.eligible(rlzyId));
        candidates(rlzyId, true, null, counter);
        return counter.matched();
    }

    default Optional<String> approvalSession(String decisionId, String rlzyId) {
        var page = new DecisionPage<Candidate>(row -> row.eligible(rlzyId), 1, 0);
        candidates(rlzyId, null, decisionId, page);
        return page.rows().stream().map(Candidate::sessionKey).findFirst();
    }

    /** 仅供权限判定，内部寄存器与真实会话标识不进入审批列表。 */
    record Candidate(ApprovalItem item, String sessionKey, JsonNode snapshot) {
        boolean eligible(String rlzyId) {
            for (var member : snapshot.path("eligible_rlzy_ids")) {
                if (rlzyId.equals(member.textValue())) {
                    return true;
                }
            }
            return false;
        }
    }

    /** 面向组内成员的审批视图，仅映射受控摘要及作答元数据。 */
    record ApprovalItem(String decisionId, String groupId, String agentId, int pinnedAgentRevision, String toolName,
                        String requesterName, String requesterDeptName, String summary, int revision,
                        DecisionSnapshot.Status status, Instant createdAt, Instant expiresAt,
                        String answeredByName, Instant answeredAt, String sessionKey) {
    }
}
