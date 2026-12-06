package com.company.hrms.astra.protocol;

import java.util.Map;

final class ProtocolFields {

    private ProtocolFields() {
    }

    static void require(boolean valid, String field) {
        if (!valid) {
            throw new AstraException(ErrorCode.E_RELATION, "协议字段缺失或无效", Map.of("field", field));
        }
    }

    static void requireText(String value, String field) {
        require(value != null && !value.isBlank(), field);
    }
}
