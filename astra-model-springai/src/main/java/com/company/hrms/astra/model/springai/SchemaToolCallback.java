package com.company.hrms.astra.model.springai;

import com.company.hrms.astra.spi.tool.ToolSchema;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

final class SchemaToolCallback implements ToolCallback {
    private final ToolDefinition definition;

    SchemaToolCallback(ToolSchema schema) {
        definition = ToolDefinition.builder()
                .name(schema.name())
                .description(schema.description())
                .inputSchema(schema.inputSchema().toString())
                .build();
    }

    @Override
    public ToolDefinition getToolDefinition() {
        return definition;
    }

    @Override
    public String call(String input) {
        // 外部执行只能经过 Astra 的权限、审批和副作用账本。
        throw new UnsupportedOperationException("工具须由 Astra 内核执行");
    }

    @Override
    public String call(String input, ToolContext context) {
        throw new UnsupportedOperationException("工具须由 Astra 内核执行");
    }
}
