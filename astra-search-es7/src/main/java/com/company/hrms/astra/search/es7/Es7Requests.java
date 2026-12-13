package com.company.hrms.astra.search.es7;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.Map;
import java.util.function.Supplier;

final class Es7Requests {
    private Es7Requests() {
    }

    static <T> T call(String operation, Supplier<T> request) {
        try {
            return request.get();
        } catch (AstraException failure) {
            throw failure;
        } catch (RuntimeException cause) {
            throw new AstraException(ErrorCode.E_SEAM_MISSING, "ES7 请求失败", Map.of("operation", operation), cause);
        }
    }

    static void require(boolean condition, String message) {
        if (!condition) {
            throw new AstraException(ErrorCode.E_RELATION, message);
        }
    }

    static String text(JsonNode node, String field) {
        var value = node.path(field);
        require(value.isTextual() && !value.textValue().isBlank(), "ES7 响应缺少字段 " + field);
        return value.textValue();
    }
}
