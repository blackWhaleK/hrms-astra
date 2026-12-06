package com.company.hrms.astra.store.pg.mapper;

import com.company.hrms.astra.ledger.DecisionSnapshot;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** 管理端对账的只读投影。调用方提供已验证的管理员身份。 */
@Mapper
public interface ReconciliationMapper {
    Optional<String> sessionKey(@Param("decisionId") String decisionId);

    List<Item> list(@Param("pending") boolean pending, @Param("limit") int limit, @Param("offset") int offset);

    /** 仅返回脱敏摘要、原幂等键、围栏和人工对账的作答信息。 */
    record Item(String decisionId, String sessionKey, String effectId, String groupId, String agentId,
                String toolName, String requesterName, String requesterDeptName, String summary,
                boolean fencePending, DecisionSnapshot.Status status, int revision, Instant createdAt,
                String answeredByName, Instant answeredAt, String answerReason) {
    }
}
