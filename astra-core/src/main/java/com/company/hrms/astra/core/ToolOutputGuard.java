package com.company.hrms.astra.core;

import com.company.hrms.astra.protocol.Trust;
import com.company.hrms.astra.spi.tool.ToolMeta;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/** 无状态输出守卫，供对话和外部调用共用同一 UTF-8 字节上限与不可信信封。 */
public final class ToolOutputGuard {
    private static final Pattern CONTROL = Pattern.compile(
            "(?im)^[\\t ]*(?:\\[(?:system|assistant|developer|tool|repeat reminder)\\]|(?:system|assistant|developer|tool)\\s*:)");
    private static final String TRUNCATED = "…[truncated]";

    private ToolOutputGuard() {
    }

    public static String render(String toolName, String text, Trust trust, String reminder) {
        String start = trust == Trust.UNTRUSTED ? "<untrusted_tool_data tool=\"" + toolName + "\">\n" : "";
        String end = trust == Trust.UNTRUSTED ? "\n</untrusted_tool_data>" : "";
        String body = trust == Trust.UNTRUSTED ? sanitize(text) : text;
        String suffix = reminder == null ? "" : "\n" + reminder;
        int available = ToolMeta.DEFAULT_OUTPUT_MAX_BYTES - bytes(start) - bytes(end) - bytes(suffix);
        return start + truncate(body, available) + end + suffix;
    }

    private static String sanitize(String text) {
        return CONTROL.matcher(text).replaceAll("[data] ").replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static String truncate(String text, int available) {
        if (bytes(text) <= available) {
            return text;
        }
        int limit = available - bytes(TRUNCATED);
        int used = 0;
        int index = 0;
        while (index < text.length()) {
            int codePoint = text.codePointAt(index);
            String character = new String(Character.toChars(codePoint));
            int size = bytes(character);
            if (used + size > limit) {
                break;
            }
            used += size;
            index += character.length();
        }
        return text.substring(0, index) + TRUNCATED;
    }

    private static int bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8).length;
    }
}
