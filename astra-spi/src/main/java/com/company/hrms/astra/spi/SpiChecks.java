package com.company.hrms.astra.spi;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** 对 SPI 契约字段提供一致的业务错误，并复制可变的输入快照。 */
public final class SpiChecks {

    private static final int MAX_JSON_DEPTH = StreamReadConstraints.defaults().getMaxNestingDepth();

    private SpiChecks() {
    }

    public static void require(boolean valid, String field) {
        if (!valid) {
            throw new AstraException(ErrorCode.E_RELATION, "SPI 字段缺失或无效", Map.of("field", field));
        }
    }

    public static boolean hasText(String text) {
        return text != null && !text.isBlank();
    }

    public static void text(String text, String field) {
        require(hasText(text), field);
    }

    public static <T> List<T> list(List<T> values, String field) {
        require(values != null, field);
        for (T value : values) {
            require(value != null, field);
        }
        return List.copyOf(values);
    }

    public static Set<String> names(Collection<String> names, String field) {
        require(names != null, field);
        var snapshot = new TreeSet<String>();
        for (String name : names) {
            text(name, field);
            require(snapshot.add(name), field);
        }
        return Collections.unmodifiableSet(snapshot);
    }

    public static JsonNode jsonObject(JsonNode value, String field) {
        require(value != null && value.isObject(), field);
        return json(value, field);
    }

    public static JsonNode json(JsonNode value, String field) {
        validateJson(value, field, 0);
        return value.deepCopy();
    }

    private static void validateJson(JsonNode value, String field, int depth) {
        require(value != null && depth <= MAX_JSON_DEPTH, field);
        switch (value.getNodeType()) {
            case OBJECT, ARRAY -> value.forEach(child -> validateJson(child, field, depth + 1));
            case STRING, BOOLEAN, NULL -> { }
            case NUMBER -> require(Double.isFinite(value.doubleValue()), field);
            // Java 对象节点和二进制节点可保留可变引用，无法作为 JSON 快照共享。
            default -> require(false, field);
        }
    }
}
