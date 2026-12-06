package com.company.hrms.astra.store.pg.typehandler;

import com.fasterxml.jackson.databind.JsonNode;

/** 线程安全的 JSONB 处理器，保留事件和投影的 JSON 树结构。 */
public final class JsonNodeJsonbTypeHandler extends JsonbTypeHandler<JsonNode> {
    public JsonNodeJsonbTypeHandler() {
        super(JsonNode.class);
    }
}
