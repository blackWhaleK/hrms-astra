package com.company.hrms.astra.ledger;

import com.company.hrms.astra.protocol.OpState;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static com.company.hrms.astra.protocol.EventTypes.*;

final class TraceMessages {
    private static final RegisterCell.Key OP = new RegisterCell.Key(OpState.REGISTER, OpState.REGISTER_KEY);
    private static final String COMPACTION_PHASE = "compaction";
    private static final String PAYSLIP = "hr_payslip";
    private static final Pattern PERSONAL_NUMBER = Pattern.compile(
            "(?<![0-9])(?:[0-9](?:[ -]?[0-9]){16}[ -]?[0-9Xx]"
                    + "|[0-9](?:[ -]?[0-9]){15,18}|[0-9](?:[ -]?[0-9]){10})(?![0-9])");

    private TraceMessages() {
    }

    static Trace.MessageContext context(LedgerState state, long fromSeq) {
        var op = state.registers().get(OP);
        boolean compact = op != null && COMPACTION_PHASE
                .equals(op.value().path("phase").path("kind").textValue());
        return new Trace.MessageContext(fromSeq, compact);
    }

    static Trace.Message project(StoredEvent row) {
        var event = row.event();
        if (row.hasEncryptedDetails() && !TOOL_RESULT.equals(event.type())) {
            return null;
        }
        var data = event.data();
        return switch (event.type()) {
            case USER_MESSAGE -> message(Trace.MessageRole.USER, data.path("text").asText(), List.of());
            case ASSISTANT_MESSAGE -> assistant(data);
            case TOOL_RESULT -> tool(data, row.hasEncryptedDetails());
            case COMPACTION_SUMMARY -> message(Trace.MessageRole.USER,
                    "先前对话摘要：" + data.path("summaryText").asText(), List.of());
            default -> null;
        };
    }

    private static Trace.Message assistant(JsonNode data) {
        if (data.has("correction")) {
            return message(Trace.MessageRole.USER, "运行时格式纠偏：" + data.path("correction").asText()
                    + "。请使用结构化工具调用或给出简洁完整的回答。", List.of());
        }
        var calls = new ArrayList<Trace.ToolReference>();
        data.path("toolCalls").forEach(call -> calls.add(toolReference(call)));
        return message(Trace.MessageRole.ASSISTANT, data.path("text").asText(), calls);
    }

    private static Trace.Message tool(JsonNode data, boolean protectedDetails) {
        var tool = toolReference(data);
        // 工资条和带受保护明细的工具只显示占位。投影既不读取密文，也不使用该行的正文载荷。
        String text = protectedDetails || PAYSLIP.equals(tool.toolName())
                ? "受保护的工具结果仅可通过授权明细查看。"
                : data.path("summaryText").asText();
        return message(Trace.MessageRole.TOOL, text, List.of(tool));
    }

    private static Trace.ToolReference toolReference(JsonNode data) {
        return new Trace.ToolReference(data.path(LedgerFields.TOOL_USE_ID).textValue(),
                data.path(LedgerFields.TOOL_NAME).textValue());
    }

    private static Trace.Message message(Trace.MessageRole role, String text, List<Trace.ToolReference> tools) {
        // 工具摘要已经过业务权限裁剪，额外屏蔽正文中可能出现的常见手机号、证件号和卡号。
        return new Trace.Message(role, PERSONAL_NUMBER.matcher(text).replaceAll("****"), tools);
    }
}
