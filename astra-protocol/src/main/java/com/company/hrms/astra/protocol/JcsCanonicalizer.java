package com.company.hrms.astra.protocol;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** RFC 8785 JSON 规范化器，输出可跨运行时重复计算摘要的 UTF-8 字节。 */
public final class JcsCanonicalizer {

    private static final ObjectReader JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build()
            .reader();
    private static final int MAX_NESTING_DEPTH = StreamReadConstraints.defaults().getMaxNestingDepth();
    private static final String LOWER_HEX = "0123456789abcdef";

    private JcsCanonicalizer() {
    }

    public static byte[] canonicalize(String json) {
        ProtocolFields.require(json != null, "json");
        try {
            return canonicalize(JSON.readTree(json));
        } catch (JsonProcessingException cause) {
            throw new AstraException(ErrorCode.E_RELATION, "JCS 输入不是有效的 JSON",
                    Map.of("field", "json"), cause);
        }
    }

    public static byte[] canonicalize(JsonNode value) {
        ProtocolFields.require(value != null, "json");
        StringBuilder output = new StringBuilder();
        write(value, output, 0);
        return output.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void write(JsonNode value, StringBuilder output, int depth) {
        ProtocolFields.require(depth <= MAX_NESTING_DEPTH, "json.depth");
        switch (value.getNodeType()) {
            case OBJECT -> writeObject(value, output, depth);
            case ARRAY -> writeArray(value, output, depth);
            case STRING -> writeString(value.textValue(), output);
            case NUMBER -> output.append(JcsNumber.format(value.doubleValue()));
            case BOOLEAN -> output.append(value.booleanValue());
            case NULL -> output.append("null");
            default -> throw new AstraException(ErrorCode.E_RELATION, "JCS 输入包含非 JSON 节点",
                    Map.of("field", "json"));
        }
    }

    private static void writeObject(JsonNode value, StringBuilder output, int depth) {
        List<String> names = new ArrayList<>(value.size());
        value.fieldNames().forEachRemaining(names::add);
        // Java String 的自然顺序按原始 UTF-16 码元排序，符合 JCS 的属性排序规则。
        Collections.sort(names);

        output.append('{');
        for (int index = 0; index < names.size(); index++) {
            if (index > 0) {
                output.append(',');
            }
            String name = names.get(index);
            writeString(name, output);
            output.append(':');
            write(value.get(name), output, depth + 1);
        }
        output.append('}');
    }

    private static void writeArray(JsonNode value, StringBuilder output, int depth) {
        output.append('[');
        for (int index = 0; index < value.size(); index++) {
            if (index > 0) {
                output.append(',');
            }
            write(value.get(index), output, depth + 1);
        }
        output.append(']');
    }

    private static void writeString(String value, StringBuilder output) {
        output.append('"');
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (Character.isHighSurrogate(character)) {
                // 先拒绝孤立代理项，否则 UTF-8 编码可能静默替换字符并产生相同哈希。
                ProtocolFields.require(index + 1 < value.length()
                        && Character.isLowSurrogate(value.charAt(index + 1)), "json.unicode");
                output.append(character).append(value.charAt(++index));
                continue;
            }
            ProtocolFields.require(!Character.isLowSurrogate(character), "json.unicode");
            writeCharacter(character, output);
        }
        output.append('"');
    }

    private static void writeCharacter(char character, StringBuilder output) {
        switch (character) {
            case '"' -> output.append("\\\"");
            case '\\' -> output.append("\\\\");
            case '\b' -> output.append("\\b");
            case '\t' -> output.append("\\t");
            case '\n' -> output.append("\\n");
            case '\f' -> output.append("\\f");
            case '\r' -> output.append("\\r");
            default -> {
                if (character < ' ') {
                    output.append("\\u00").append(LOWER_HEX.charAt(character >>> 4))
                            .append(LOWER_HEX.charAt(character & 0xF));
                } else {
                    output.append(character);
                }
            }
        }
    }
}
