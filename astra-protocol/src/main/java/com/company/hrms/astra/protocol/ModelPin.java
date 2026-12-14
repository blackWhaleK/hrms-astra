package com.company.hrms.astra.protocol;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** 回合唯一的不可变推理快照。未装配档位目录时只锁定 Agent 的模型与流式开关。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ModelPin(String modelProvider, String model, boolean streamingEnabled) {
    public ModelPin {
        ProtocolFields.requireText(model, "model");
        if (modelProvider != null) {
            ProtocolFields.requireText(modelProvider, "modelProvider");
        }
    }

    public ObjectNode fields() {
        var fields = JsonNodeFactory.instance.objectNode();
        if (modelProvider != null) {
            fields.put("modelProvider", modelProvider);
        }
        return fields.put("model", model).put("streamingEnabled", streamingEnabled);
    }
}
