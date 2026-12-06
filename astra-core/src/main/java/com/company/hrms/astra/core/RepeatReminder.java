package com.company.hrms.astra.core;

import com.company.hrms.astra.ledger.LedgerSnapshot;
import com.company.hrms.astra.protocol.JcsCanonicalizer;
import com.company.hrms.astra.protocol.Sha256;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Set;
import java.util.regex.Pattern;

import static com.company.hrms.astra.protocol.EventTypes.TOOL_RESULT;

final class RepeatReminder {
    private static final Set<String> VOLATILE = Set.of("at", "timestamp", "durationMs", "elapsedMs",
            "latencyMs", "createdAt", "updatedAt");
    private static final Pattern CLOCK_TEXT = Pattern.compile(
            "\\b\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(?:\\.\\d+)?(?:Z|[+-]\\d{2}:\\d{2})\\b|\\b\\d+(?:\\.\\d+)?\\s*ms\\b");
    private static final Set<Integer> REMIND_AT = Set.of(3, 5, 8);
    private static final String MESSAGE = "[Repeat reminder] 相同工具和参数已连续返回相同结果，请调整查询或作答。";

    private RepeatReminder() {
    }

    static String fingerprint(ToolExecution call, String result) {
        var content = CoreJson.JSON.createArrayNode().add(call.name()).add(call.target().argsHash()).add(normalize(result));
        return Sha256.hex(JcsCanonicalizer.canonicalize(content));
    }

    static String reminder(LedgerSnapshot snapshot, String fingerprint) {
        int count = 1;
        for (int index = snapshot.events().size() - 1; index >= 0; index--) {
            var event = snapshot.events().get(index).event();
            if (TOOL_RESULT.equals(event.type())) {
                if (!fingerprint.equals(event.data().path("resultFingerprint").asText())) {
                    break;
                }
                count++;
            }
        }
        return REMIND_AT.contains(count) ? MESSAGE : null;
    }

    private static String normalize(String value) {
        try {
            var parsed = CoreJson.JSON.readTree(value);
            if (parsed != null && !parsed.isMissingNode()) {
                strip(parsed);
                return new String(JcsCanonicalizer.canonicalize(parsed), java.nio.charset.StandardCharsets.UTF_8);
            }
        } catch (JsonProcessingException | com.company.hrms.astra.protocol.AstraException notJson) {
            return CLOCK_TEXT.matcher(value).replaceAll("");
        }
        return CLOCK_TEXT.matcher(value).replaceAll("");
    }

    private static void strip(JsonNode node) {
        if (node instanceof ObjectNode object) {
            object.remove(VOLATILE);
        }
        if (node.isContainerNode()) {
            node.forEach(RepeatReminder::strip);
        }
    }
}
