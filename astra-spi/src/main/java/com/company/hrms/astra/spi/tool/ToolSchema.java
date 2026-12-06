package com.company.hrms.astra.spi.tool;

import com.company.hrms.astra.spi.SpiChecks;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.regex.Pattern;

/** 可披露给模型的工具定义快照，只包含名称、说明与参数 Schema。 */
public record ToolSchema(String name, String description, JsonNode inputSchema) {

    private static final Pattern TOOL_NAME = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    public ToolSchema {
        requireName(name, "name");
        SpiChecks.text(description, "description");
        inputSchema = SpiChecks.jsonObject(inputSchema, "inputSchema");
    }

    @Override
    public JsonNode inputSchema() {
        return inputSchema.deepCopy();
    }

    static void requireName(String name, String field) {
        SpiChecks.require(name != null && TOOL_NAME.matcher(name).matches(), field);
    }
}
