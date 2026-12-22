package com.company.hrms.astra.ledger;

import com.company.hrms.astra.ledger.DecisionSnapshot.Answer;
import com.company.hrms.astra.ledger.DecisionSnapshot.Kind;
import com.company.hrms.astra.ledger.DecisionSnapshot.Request;
import com.company.hrms.astra.ledger.DecisionSnapshot.Status;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.protocol.Event;
import com.company.hrms.astra.protocol.EventTypes;
import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Objects;

import static com.company.hrms.astra.ledger.LedgerFields.*;

/** 审批寄存器的纯函数折叠。完整请求快照参与每次比较，防止审批后变更获批参数。 */
public final class DecisionReducer {

    private static final String ANSWERED_BY = "answered_by_rlzy_id";

    private DecisionReducer() {
    }

    public static DecisionSnapshot reduce(DecisionSnapshot previous, Event event) {
        require(EventTypes.DECISION_STATE.equals(event.type()) && EventTypes.DECISION_STATE.equals(event.register()),
                "决策事件必须写入 decision/state");
        JsonNode data = event.data();
        Request request = request(event, data);
        Status status = enumValue(Status.class, text(data, "status"));
        int revision = positiveInt(data, "revision");
        Answer answer = answer(data);
        require(request.decisionId().equals(event.registerKey()), "决策标识与寄存器键不一致");
        var next = new DecisionSnapshot(request, revision, status, answer);
        if (request.kind() == Kind.USER_QUESTION) {
            // 本人提问不能被替换为任意审批组，消费时仍须保留原答复。
            var eligible = data.path("eligible_rlzy_ids");
            require(request.groupId().equals(DecisionSnapshot.OWNER_GROUP) && !request.forbidSelfApproval()
                    && eligible.isArray() && eligible.size() == 1
                    && request.requesterRlzyId().equals(eligible.get(0).textValue())
                    && request.requesterRlzyId().equals(event.actor().rlzyId()), "提问仅限会话本人");
            boolean replied = status == Status.APPROVED || status == Status.CONSUMED;
            require(replied == data.hasNonNull("response"), "提问答复与决策状态不符");
        }
        validateTransition(previous, next, event);
        return next;
    }

    private static void validateTransition(DecisionSnapshot previous, DecisionSnapshot next, Event event) {
        if (previous == null) {
            require(next.revision() == 1 && next.status() == Status.PENDING && next.answer() == null,
                    "决策必须从 revision=1 的待审批请求开始");
            return;
        }
        require((long) next.revision() == (long) previous.revision() + 1, "决策 revision 不连续");
        require(previous.request().equals(next.request()), "决策修订不得修改初始请求");

        // 须回放旧版本的过期对账事件，但只有未知结果可从历史 EXPIRED 进入作答终态。
        boolean reconciliation = previous.request().kind() == Kind.UNKNOWN_OUTCOME;
        boolean answered = next.status() == Status.APPROVED || next.status() == Status.REJECTED;
        boolean allowed = switch (previous.status()) {
            case PENDING -> answered || next.status() == Status.EXPIRED;
            case EXPIRED -> reconciliation && answered;
            case APPROVED -> !reconciliation && next.status() == Status.CONSUMED;
            case REJECTED, CONSUMED -> false;
        };
        require(allowed, "非法决策状态跃迁");
        validateAnswer(previous, next, event);
    }

    private static void validateAnswer(DecisionSnapshot previous, DecisionSnapshot next, Event event) {
        Answer answer = next.answer();
        if (next.status() == Status.CONSUMED) {
            require(Objects.equals(answer, previous.answer()), "消费不得替换原审批决定");
            return;
        }
        if (next.status() == Status.EXPIRED) {
            require(answer == null, "过期决策不能携带作答记录");
            return;
        }
        require(answer != null && event.actor().rlzyId().equals(answer.answeredByRlzyId()), "作答人与事件身份不一致");
        if (next.request().forbidSelfApproval()
                && (next.status() == Status.APPROVED || next.request().kind() == Kind.UNKNOWN_OUTCOME)) {
            require(!next.request().requesterRlzyId().equals(answer.answeredByRlzyId()), "决策禁止申请人自行作答");
        }
    }

    private static Request request(Event event, JsonNode data) {
        JsonNode args = data.path("argsPreview");
        JsonNode forbidSelf = data.path("forbidSelfApproval");
        require(!args.isMissingNode() && forbidSelf.isBoolean(), "审批参数预览或自批策略缺失");
        Instant createdAt = instant(data, "createdAt");
        Instant expiresAt = instant(data, "expiresAt");
        require(expiresAt.isAfter(createdAt), "审批有效期必须晚于创建时间");
        Kind kind = enumValue(Kind.class, text(data, "kind"));
        return new Request(text(data, DECISION_ID), event.sessionKey(), positiveInt(data, TURN),
                positiveInt(data, "pinnedAgentRevision"), kind, text(data, "groupId"), text(data, "requester_rlzy_id"),
                text(data, "requesterName"), optionalText(data, "requesterDeptName"), text(data, "agentId"),
                text(data, TOOL_NAME), text(data, TOOL_USE_ID), text(data, "summary"), args,
                forbidSelf.booleanValue(), expiresAt, createdAt);
    }

    private static Answer answer(JsonNode data) {
        String rlzyId = optionalText(data, ANSWERED_BY);
        if (rlzyId == null) {
            require(data.path("answeredByName").isMissingNode() || data.path("answeredByName").isNull(),
                    "作答记录缺少人员标识");
            require(optionalText(data, "answerReason") == null && optionalText(data, "answeredAt") == null,
                    "作答记录缺少人员标识");
            return null;
        }
        return new Answer(rlzyId, text(data, "answeredByName"), optionalText(data, "answerReason"),
                instant(data, "answeredAt"), data.get("response"));
    }

    private static Instant instant(JsonNode data, String field) {
        try {
            return Instant.parse(text(data, field));
        } catch (DateTimeParseException cause) {
            throw new AstraException(ErrorCode.E_RELATION, "审批时间格式无效", Map.of("field", field), cause);
        }
    }

    private static <E extends Enum<E>> E enumValue(Class<E> type, String value) {
        try {
            return Enum.valueOf(type, value);
        } catch (IllegalArgumentException cause) {
            throw new AstraException(ErrorCode.E_RELATION, "未知审批枚举值", Map.of("field", type.getSimpleName()), cause);
        }
    }
}
