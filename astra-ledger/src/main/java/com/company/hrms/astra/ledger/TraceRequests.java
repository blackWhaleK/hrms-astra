package com.company.hrms.astra.ledger;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.protocol.Event;
import com.company.hrms.astra.protocol.Sha256;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

final class TraceRequests {

    private TraceRequests() {
    }

    static Trace.RequestHeader project(Event event, Map<String, ContentBlob> blobs, Trace.Usage usage,
                                       Trace.MessageContext messages) {
        JsonNode data = event.data();
        Trace.Hashes hashes = new Trace.Hashes(text(data, "promptPrefixHash"), text(data, "fullPromptHash"),
                text(data, "toolSchemaHash"), text(data, "promptSectionsBlobHash"), text(data, "toolSchemasBlobHash"));
        JsonNode promptBlob = blob(event.seq(), hashes.promptSectionsBlobHash(), ContentBlob.Kind.PROMPT_SECTIONS, blobs);
        JsonNode toolsBlob = blob(event.seq(), hashes.toolSchemasBlobHash(), ContentBlob.Kind.TOOL_SCHEMAS, blobs);
        return new Trace.RequestHeader(text(data, "agentId"), data.path(LedgerFields.AGENT_REVISION).intValue(),
                hashes, promptParts(promptBlob == null ? data.path("promptSections") : promptBlob),
                toolNames(data.path("disclosedTools")), skills(data.path("loadedSkills")), schemas(toolsBlob),
                text(data, "model"), text(data, "modelProvider"),
                data.has("streamingEnabled") ? data.path("streamingEnabled").booleanValue() : null, usage, messages);
    }

    private static JsonNode blob(long seq, String reference, ContentBlob.Kind kind, Map<String, ContentBlob> blobs) {
        if (reference == null) {
            return null;
        }
        LedgerFields.integrity(Sha256.isValidHex(reference), seq, "Trace 内容摘要格式无效");
        ContentBlob blob = blobs.get(reference);
        if (blob == null) {
            return null;
        }
        LedgerFields.integrity(blob.kind() == kind, seq, "Trace 内容快照类型不匹配");
        try {
            LedgerFields.integrity(Sha256.constantTimeEquals(reference, blob.sha256()), seq, "Trace 内容摘要不匹配");
        } catch (AstraException cause) {
            if (cause.code() == ErrorCode.E_LEDGER_INTEGRITY) {
                throw cause;
            }
            throw new AstraException(ErrorCode.E_LEDGER_INTEGRITY, "Trace 内容无法规范化", Map.of("seq", seq), cause);
        }
        return blob.payload();
    }

    private static List<Trace.PromptPart> promptParts(JsonNode nodes) {
        var parts = new ArrayList<Trace.PromptPart>();
        for (JsonNode node : nodes) {
            if (node.isObject()) {
                parts.add(new Trace.PromptPart(text(node, "name"), text(node, "source"), revision(node, "revision"),
                        text(node, "sha256"), text(node, "text")));
            }
        }
        return parts;
    }

    private static List<String> toolNames(JsonNode nodes) {
        var names = new ArrayList<String>();
        for (JsonNode node : nodes) {
            String name = node.isTextual() ? node.textValue() : text(node, "name");
            if (name != null) {
                names.add(name);
            }
        }
        return names;
    }

    private static List<Trace.LoadedSkill> skills(JsonNode nodes) {
        var skills = new ArrayList<Trace.LoadedSkill>();
        for (JsonNode node : nodes) {
            String id = node.isTextual() ? node.textValue() : text(node, "skillId");
            if (id != null) {
                skills.add(new Trace.LoadedSkill(id, revision(node, "revisionNo")));
            }
        }
        return skills;
    }

    private static List<Trace.ToolSchemaView> schemas(JsonNode nodes) {
        if (nodes == null) {
            return List.of();
        }
        var schemas = new ArrayList<Trace.ToolSchemaView>();
        for (JsonNode node : nodes) {
            if (text(node, "name") != null) {
                schemas.add(new Trace.ToolSchemaView(text(node, "name"), text(node, "description"), node.get("inputSchema")));
            }
        }
        return schemas;
    }

    private static String revision(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isIntegralNumber() ? value.asText() : value.textValue();
    }

    private static String text(JsonNode node, String field) {
        return node.path(field).textValue();
    }
}
