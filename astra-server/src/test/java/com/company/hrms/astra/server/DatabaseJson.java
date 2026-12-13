package com.company.hrms.astra.server;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

final class DatabaseJson {
    private static final ObjectMapper JSON = new ObjectMapper();

    private DatabaseJson() {
    }

    static JsonNode read(String text) {
        try {
            return JSON.readTree(text);
        } catch (JsonProcessingException malformed) {
            throw new AssertionError("账本数据无法解析", malformed);
        }
    }
}
