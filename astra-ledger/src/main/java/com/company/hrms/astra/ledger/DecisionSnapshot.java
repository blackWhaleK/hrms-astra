package com.company.hrms.astra.ledger;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;

/** 审批、本人提问或人工对账寄存器快照，原始请求身份与后续决定分开保存。 */
public record DecisionSnapshot(Request request, int revision, Status status, Answer answer) {

    public static final String OWNER_GROUP = "self:owner";

    /** 首次请求锁定的审批、路由及展示数据，后续修订不得修改。 */
    public record Request(
            String decisionId,
            String sessionKey,
            int turn,
            int pinnedAgentRevision,
            Kind kind,
            String groupId,
            @JsonProperty("requester_rlzy_id") String requesterRlzyId,
            String requesterName,
            String requesterDeptName,
            String agentId,
            String toolName,
            String toolUseId,
            String summary,
            JsonNode argsPreview,
            boolean forbidSelfApproval,
            Instant expiresAt,
            Instant createdAt
    ) {
        public Request {
            LedgerFields.require(argsPreview != null, "审批参数预览缺失");
            argsPreview = argsPreview.deepCopy();
        }

        @Override
        public JsonNode argsPreview() {
            return argsPreview.deepCopy();
        }
    }

    /** 作答证据，消费时保留审批人、原因和时间。 */
    public record Answer(@JsonProperty("answered_by_rlzy_id") String answeredByRlzyId, String answeredByName,
                         String reason, Instant answeredAt, JsonNode response) {
        public Answer {
            response = response == null ? null : response.deepCopy();
        }

        public Answer(String rlzyId, String name, String reason, Instant at) {
            this(rlzyId, name, reason, at, null);
        }

        @Override
        public JsonNode response() {
            return response == null ? null : response.deepCopy();
        }
    }

    /** 工具审批、本人提问与未知副作用人工对账。 */
    public enum Kind {
        TOOL_APPROVAL,
        USER_QUESTION,
        UNKNOWN_OUTCOME
    }

    /** 人工核对下游单据的结论，对应未知结果决策的两种终态。 */
    public enum ReconciliationOutcome {
        CONFIRMED_CREATED,
        CONFIRMED_NOT_CREATED;

        public static ReconciliationOutcome fromStatus(Status status) {
            return switch (status) {
                case APPROVED -> CONFIRMED_CREATED;
                case REJECTED -> CONFIRMED_NOT_CREATED;
                default -> throw new IllegalArgumentException("对账尚未完结");
            };
        }
    }

    /** 决策寄存器的可持久化状态。 */
    public enum Status {
        PENDING,
        APPROVED,
        REJECTED,
        EXPIRED,
        CONSUMED
    }
}
