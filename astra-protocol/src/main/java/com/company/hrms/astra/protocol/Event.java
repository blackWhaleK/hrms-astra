package com.company.hrms.astra.protocol;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.List;

/** 不可变账本事件。敏感界面明细仅通过显式访问器交给加密或授权展示流程。 */
public record Event(
        String sessionKey,
        long seq,
        String type,
        String lane,
        Origin origin,
        Trust trust,
        String register,
        String registerKey,
        List<Long> sourceEventSeqs,
        boolean ignorable,
        JsonNode data,
        @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) JsonNode uiDetails,
        Actor actor,
        Instant at
) {
    public static final String MAIN_LANE = "main";

    public Event {
        ProtocolFields.requireText(sessionKey, "sessionKey");
        ProtocolFields.require(seq > 0, "seq");
        ProtocolFields.requireText(type, "type");
        ProtocolFields.requireText(lane, "lane");
        ProtocolFields.require(origin != null, "origin");
        ProtocolFields.require(trust != null, "trust");
        ProtocolFields.require(actor != null, "actor");
        ProtocolFields.require(at != null, "at");
        ProtocolFields.require(sourceEventSeqs != null, "sourceEventSeqs");
        ProtocolFields.require(sourceEventSeqs.stream().allMatch(source -> source != null && source > 0),
                "sourceEventSeqs");
        sourceEventSeqs = List.copyOf(sourceEventSeqs);
        validateJson(data, "data");
        data = data.deepCopy();
        if (uiDetails != null) {
            validateJson(uiDetails, "uiDetails");
            uiDetails = uiDetails.deepCopy();
        }
    }

    @Override
    public JsonNode data() {
        return data.deepCopy();
    }

    @Override
    public JsonNode uiDetails() {
        return uiDetails == null ? null : uiDetails.deepCopy();
    }

    boolean hasUiDetails() {
        return uiDetails != null;
    }

    @Override
    public String toString() {
        return "Event[sessionKey=" + sessionKey + ", seq=" + seq + ", type=" + type + "]";
    }

    private static void validateJson(JsonNode node, String field) {
        ProtocolFields.require(node != null, field);
        switch (node.getNodeType()) {
            case OBJECT, ARRAY -> node.forEach(child -> validateJson(child, field));
            case STRING, NUMBER, BOOLEAN, NULL -> { }
            // POJO/Binary 节点可持有可变 Java 对象，deepCopy 无法保证快照隔离。
            default -> ProtocolFields.require(false, field);
        }
    }
}
