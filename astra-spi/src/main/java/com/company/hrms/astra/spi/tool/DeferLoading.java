package com.company.hrms.astra.spi.tool;

import com.company.hrms.astra.spi.SpiChecks;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import com.fasterxml.jackson.databind.JsonNode;

/** 工具 Schema 的披露方式，JSON 保留规格定义的 false、true 和 AUTO。 */
public enum DeferLoading {
    EAGER(false),
    DEFERRED(true),
    AUTO("AUTO");

    private final Object wireValue;

    DeferLoading(Object wireValue) {
        this.wireValue = wireValue;
    }

    @JsonValue
    public Object wireValue() {
        return wireValue;
    }

    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static DeferLoading fromJson(JsonNode json) {
        if (json != null && json.isBoolean()) {
            return json.booleanValue() ? DEFERRED : EAGER;
        }
        SpiChecks.require(json != null && "AUTO".equals(json.textValue()), "deferLoading");
        return AUTO;
    }
}
