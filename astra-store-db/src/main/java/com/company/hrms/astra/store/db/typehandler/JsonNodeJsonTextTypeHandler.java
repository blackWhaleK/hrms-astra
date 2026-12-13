package com.company.hrms.astra.store.db.typehandler;

import com.fasterxml.jackson.databind.JsonNode;

/** 线程安全的 JSON 处理器，保留事件和投影的 JSON 树结构。 */
public final class JsonNodeJsonTextTypeHandler extends JsonTextTypeHandler<JsonNode> {
    public JsonNodeJsonTextTypeHandler() {
        super(JsonNode.class);
    }
}
