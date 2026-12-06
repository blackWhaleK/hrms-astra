package com.company.hrms.astra.ledger;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.Map;

final class LedgerFields {

    static final String TURN = "turn";
    static final String STEP = "step";
    static final String AGENT_REVISION = "agentRevision";
    static final String TOOL_USE_ID = "toolUseId";
    static final String TOOL_NAME = "toolName";
    static final String EFFECT_ID = "effectId";
    static final String DECISION_ID = "decisionId";
    static final String REASON = "reason";
    static final String PARKED = "parked";

    private LedgerFields() {
    }

    static void require(boolean valid, String message) {
        if (!valid) {
            throw new AstraException(ErrorCode.E_RELATION, message);
        }
    }

    static String text(JsonNode object, String field) {
        String value = optionalText(object, field);
        require(value != null, "缺少事件字段 " + field);
        return value;
    }

    static String optionalText(JsonNode object, String field) {
        JsonNode value = object.path(field);
        if (value.isMissingNode() || value.isNull()) {
            return null;
        }
        require(value.isTextual() && !value.textValue().isBlank(), "事件字段无效 " + field);
        return value.textValue();
    }

    static int positiveInt(JsonNode object, String field) {
        JsonNode value = object.path(field);
        require(value.isIntegralNumber() && value.canConvertToInt() && value.intValue() > 0,
                "事件字段必须为正整数 " + field);
        return value.intValue();
    }

    static void integrity(boolean valid, long seq, String message) {
        if (!valid) {
            throw new AstraException(ErrorCode.E_LEDGER_INTEGRITY, message, Map.of("seq", seq));
        }
    }
}
