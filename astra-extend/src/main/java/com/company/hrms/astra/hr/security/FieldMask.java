package com.company.hrms.astra.hr.security;

import com.company.hrms.astra.spi.SpiChecks;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.List;

/** 无状态的列级脱敏器。数组元素继承当前字段路径，响应原树保持不变。 */
public final class FieldMask {
    private static final String HIDDEN = "****";

    private FieldMask() {
    }

    /** 强类型简历在构造时即丢弃原号，重复读取已脱敏的摘要时保持掩码。 */
    public static String maskPhone(String value) {
        if (value != null && value.matches("[0-9]{3}[*]{4}[0-9]{4}")) {
            return value;
        }
        return redact(value, Kind.PHONE, false);
    }

    public static JsonNode apply(JsonNode data, List<Rule> rules, boolean self) {
        JsonNode output = data.deepCopy();
        for (Rule rule : rules) {
            apply(output, rule, 0, self);
        }
        return output;
    }

    private static void apply(JsonNode node, Rule rule, int depth, boolean self) {
        if (node.isArray()) {
            node.forEach(element -> apply(element, rule, depth, self));
            return;
        }
        if (!(node instanceof ObjectNode object)) {
            return;
        }
        String field = rule.path().get(depth);
        JsonNode value = object.get(field);
        if (value == null || value.isNull()) {
            return;
        }
        if (depth + 1 < rule.path().size()) {
            apply(value, rule, depth + 1, self);
            return;
        }
        object.put(field, redact(value.textValue(), rule.kind(), self));
    }

    private static String redact(String value, Kind kind, boolean self) {
        if (value == null || !value.matches("[0-9]+[0-9Xx]")) {
            return HIDDEN;
        }
        if (kind == Kind.PHONE && value.length() == 11) {
            return value.substring(0, 3) + HIDDEN + value.substring(7);
        }
        if (kind == Kind.IDENTITY_NUMBER && self && value.length() == 18) {
            return "**************" + value.substring(14);
        }
        return HIDDEN;
    }

    /** 数据类型决定保留哪些可识别片段。 */
    public enum Kind {
        PHONE, IDENTITY_NUMBER
    }

    /** 路径由对象字段组成，沿途出现的所有数组元素均适用。 */
    public record Rule(List<String> path, Kind kind) {
        public Rule {
            path = SpiChecks.list(path, "maskFields.path");
            SpiChecks.require(!path.isEmpty() && kind != null, "maskFields");
            path.forEach(field -> SpiChecks.text(field, "maskFields.path"));
        }
    }
}
