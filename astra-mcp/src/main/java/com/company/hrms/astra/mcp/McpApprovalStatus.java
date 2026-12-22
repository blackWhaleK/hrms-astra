package com.company.hrms.astra.mcp;

import com.company.hrms.astra.core.ToolGate;
import com.company.hrms.astra.ledger.DecisionSnapshot;
import com.company.hrms.astra.ledger.LedgerSnapshot;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.protocol.EventTypes;
import com.company.hrms.astra.spi.tool.ToolSchema;
import com.company.hrms.astra.store.db.DbEventStore;
import com.company.hrms.astra.store.db.mapper.McpMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.List;

import static com.company.hrms.astra.store.db.DbMcpCatalog.MCP_ID;

/** 只读审批投影。先查本人索引，再对已验证的账本复核身份，绝不返回原始业务报文和审批意见。 */
public final class McpApprovalStatus {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String ID_PATTERN = "^[a-zA-Z0-9_-]{1,64}$";
    private static final String MOBILE_PATTERN = "(?:86-?)?1[3-9][0-9]{9}";
    private static final List<String> RECEIPT_KEYS = List.of("receipt_id", "receiptId");
    static final String NAME = "astra_approval_status_get";
    static final ToolSchema SCHEMA = schema();
    private final DbEventStore ledger;
    private final McpMapper mapper;

    public McpApprovalStatus(DbEventStore ledger, McpMapper mapper) {
        this.ledger = ledger;
        this.mapper = mapper;
    }

    private static ToolSchema schema() {
        var schema = JSON.createObjectNode().put("type", "object").put("additionalProperties", false);
        var fields = schema.putObject("properties");
        // 保持函数调用参数为扁平对象，至少传一项的约束由查询入口执行。
        fields.putObject("approvalId").put("type", "string").put("pattern", ID_PATTERN)
                .put("description", "提交写操作时返回的审批单编号，可与 sessionKey 同传。");
        fields.putObject("sessionKey").put("type", "string").put("pattern", ID_PATTERN)
                .put("description", "提交写操作时返回的会话编号，同传时必须与 approvalId 对应。");
        return new ToolSchema(NAME, "查询本人 MCP 申请进度与脱敏回执，审批号和会话号至少提供一项。", schema);
    }

    static ObjectNode pending(DecisionSnapshot.Request approval) {
        return base(approval).put("status", "PENDING_APPROVAL").put("summary", approval.summary())
                .put("approvalPath", "/#/approvals").put("expiresAt", approval.expiresAt().toString());
    }

    private static ObjectNode base(DecisionSnapshot.Request approval) {
        return JSON.createObjectNode().put("approvalId", approval.decisionId()).put("sessionKey", approval.sessionKey())
                .put("agentId", approval.agentId()).put("toolName", approval.toolName());
    }

    ObjectNode query(McpCaller caller, String raw) {
        var args = ToolGate.validate(SCHEMA, raw);
        String id = args.path("approvalId").textValue();
        String sessionKey = args.path("sessionKey").textValue();
        if (id == null && sessionKey == null) {
            throw new AstraException(ErrorCode.E_RELATION, "审批号和会话号至少提供一项");
        }
        // 两项同传时在本人名下联合匹配，不能退回任一单项查询。
        String owner = caller.actor().rlzyId();
        String session = mapper.ownedSession(caller.agentId(), owner, id, sessionKey);
        if (session == null) {
            throw forbidden();
        }
        var snapshot = ledger.load(session);
        if (snapshot.events().isEmpty()) {
            throw forbidden();
        }
        var first = snapshot.events().get(0).event();
        if (!owner.equals(first.actor().rlzyId()) || !caller.agentId().equals(first.data().path("agentId").asText())
                || !MCP_ID.equals(first.data().path("loopId").asText())) {
            throw forbidden();
        }
        var approval = decision(snapshot, DecisionSnapshot.Kind.TOOL_APPROVAL);
        if (approval == null || !caller.agentId().equals(approval.request().agentId())
                || !owner.equals(approval.request().requesterRlzyId())
                || (id != null && !id.equals(approval.request().decisionId()))) {
            throw forbidden();
        }
        var result = base(approval.request());
        return switch (approval.status()) {
            case PENDING -> Instant.now().isBefore(approval.request().expiresAt())
                    ? pending(approval.request()) : result.put("status", "EXPIRED");
            case EXPIRED, REJECTED -> result.put("status", approval.status().name());
            case APPROVED, CONSUMED -> execution(snapshot, result);
        };
    }

    private static DecisionSnapshot decision(LedgerSnapshot snapshot, DecisionSnapshot.Kind kind) {
        return snapshot.state().decisions().values().stream()
                .filter(item -> item.request().kind() == kind).findFirst().orElse(null);
    }

    private static ObjectNode execution(LedgerSnapshot snapshot, ObjectNode result) {
        var reconciliation = decision(snapshot, DecisionSnapshot.Kind.UNKNOWN_OUTCOME);
        if (reconciliation != null) {
            return switch (reconciliation.status()) {
                case PENDING, EXPIRED -> result.put("status", "UNCERTAIN_RECONCILIATION");
                case APPROVED, REJECTED -> {
                    var outcome = DecisionSnapshot.ReconciliationOutcome.fromStatus(reconciliation.status());
                    result.putObject("receipt").put("reconciliation", outcome.name());
                    yield result.put("status", reconciliation.status() == DecisionSnapshot.Status.APPROVED
                            ? "COMPLETED" : "FAILED");
                }
                case CONSUMED -> result.put("status", "FAILED");
            };
        }
        if (snapshot.state().parkedTurn() != null || snapshot.state().openTurn() != null) {
            return result.put("status", "APPROVED_RUNNING");
        }
        for (var row : snapshot.events()) {
            var event = row.event();
            if (EventTypes.TOOL_RESULT.equals(event.type()) && !event.data().has("errorCode")) {
                result.set("receipt", receipt(event.data().path("summaryText").asText()));
                return result.put("status", "COMPLETED");
            }
        }
        return result.put("status", "FAILED");
    }

    private static ObjectNode receipt(String summary) {
        // 仅从输出守卫的信封提取可识别的回执字段，拒绝透传自定义工具的任意正文。
        var receipt = JSON.createObjectNode();
        int start = summary.indexOf('{');
        int end = summary.lastIndexOf('}');
        if (start < 0 || end < start) {
            return receipt;
        }
        try {
            var payload = JSON.readTree(summary.substring(start, end + 1));
            // 仅单号字段放行长数字，统一按字符串交付，避免客户端丢失雪花 ID 精度。
            for (String key : RECEIPT_KEYS) {
                JsonNode field = payload.path(key);
                if (field.isTextual() || field.isIntegralNumber()) {
                    putSafeToken(receipt, key, field.asText());
                }
            }
            String status = payload.path("status").textValue();
            if (status != null && !status.matches("[0-9]{11,}")) {
                putSafeToken(receipt, "status", status);
            }
        } catch (JsonProcessingException malformed) {
            // 自定义回执可能被截断。无法独立校验字段时只保留成功状态。
            return receipt;
        }
        return receipt;
    }

    private static void putSafeToken(ObjectNode receipt, String key, String value) {
        if (value.matches(ID_PATTERN) && !value.matches(MOBILE_PATTERN)) {
            receipt.put(key, value);
        }
    }

    private static AstraException forbidden() {
        return new AstraException(ErrorCode.E_FORBIDDEN, "本人审批记录不可用");
    }
}
