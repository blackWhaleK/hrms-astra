package com.company.hrms.astra.store.db.mapper;

import com.company.hrms.astra.ledger.DecisionSnapshot;
import com.fasterxml.jackson.databind.JsonNode;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.session.ResultHandler;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** 管理端对账的只读投影。调用方提供已验证的管理员身份。 */
@Mapper
public interface ReconciliationMapper {
    Optional<String> sessionKey(@Param("decisionId") String decisionId);

    void fences(@Param("pending") boolean pending, ResultHandler<FenceRow> handler);

    default List<Item> list(boolean pending, int limit, int offset) {
        var page = new DecisionPage<FenceRow>(row -> row.matchesOriginal() && row.pending() == pending, limit, offset);
        fences(pending, page);
        return page.rows().stream().map(FenceRow::item).toList();
    }

    /** 原始事件提供不可变幂等键，寄存器仅判断当前是否仍是同一笔未决请求。 */
    record FenceRow(String decisionId, String sessionKey, JsonNode original, String groupId, String agentId,
                    String toolName, String requesterName, String requesterDeptName, String summary,
                    JsonNode current, DecisionSnapshot.Status status, int revision, Instant createdAt,
                    String answeredByName, Instant answeredAt, String answerReason) {
        boolean matchesOriginal() {
            return original.path("pending").asBoolean() && decisionId.equals(original.path("decisionId").textValue());
        }

        boolean pending() {
            return active() && (status == DecisionSnapshot.Status.PENDING || status == DecisionSnapshot.Status.EXPIRED);
        }

        private boolean active() {
            return current != null && decisionId.equals(current.path("decisionId").textValue());
        }

        Item item() {
            return new Item(decisionId, sessionKey, original.path("effectId").textValue(), groupId, agentId,
                    toolName, requesterName, requesterDeptName, summary, active(), status, revision,
                    createdAt, answeredByName, answeredAt, answerReason == null ? "" : answerReason);
        }
    }

    /** 仅返回脱敏摘要、原幂等键、围栏和人工对账的作答信息。 */
    record Item(String decisionId, String sessionKey, String effectId, String groupId, String agentId,
                String toolName, String requesterName, String requesterDeptName, String summary,
                boolean fencePending, DecisionSnapshot.Status status, int revision, Instant createdAt,
                String answeredByName, Instant answeredAt, String answerReason) {
    }
}
