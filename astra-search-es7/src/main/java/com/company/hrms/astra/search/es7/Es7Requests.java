package com.company.hrms.astra.search.es7;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.io.IOException;
import java.util.Map;
import java.util.function.Supplier;

final class Es7Requests {
    private static final JsonMapper JSON = new JsonMapper();

    private Es7Requests() {
    }

    static <T> T call(String operation, Supplier<T> request) {
        try {
            return request.get();
        } catch (RestClientException cause) {
            throw new AstraException(ErrorCode.E_SEAM_MISSING, "ES7 请求失败", Map.of("operation", operation), cause);
        }
    }

    static JsonNode body(JsonNode response) {
        if (response == null || !response.isObject()) {
            throw new AstraException(ErrorCode.E_RELATION, "ES7 未返回预期的 JSON 对象");
        }
        return response;
    }

    static JsonNode error(RestClientResponseException response) {
        try {
            var body = JSON.readTree(response.getResponseBodyAsByteArray());
            return body == null ? JSON.missingNode() : body.path("error");
        } catch (IOException unreadable) {
            response.addSuppressed(unreadable);
            throw response;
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
