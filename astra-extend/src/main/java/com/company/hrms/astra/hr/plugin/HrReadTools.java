package com.company.hrms.astra.hr.plugin;

import com.company.hrms.astra.protocol.Trust;
import com.company.hrms.astra.spi.hrms.HrmsGateway;
import com.company.hrms.astra.spi.hrms.HrmsGateway.ReadOperation;
import com.company.hrms.astra.spi.tool.DeferLoading;
import com.company.hrms.astra.spi.tool.ReplayPolicy;
import com.company.hrms.astra.spi.tool.Sensitivity;
import com.company.hrms.astra.spi.tool.ToolDef;
import com.company.hrms.astra.spi.tool.ToolHandler;
import com.company.hrms.astra.spi.tool.ToolInvocation;
import com.company.hrms.astra.spi.tool.ToolMeta;
import com.company.hrms.astra.spi.tool.ToolResult;
import com.company.hrms.astra.spi.tool.ToolSchema;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Set;

final class HrReadTools {
    static final String TARGET = "target_rlzy_id";
    static final String QUERY = "query";
    static final String DEPT = "dept_id";
    static final String START_DATE = "start_date";
    static final String END_DATE = "end_date";
    static final String WORK_DATE = "work_date";
    static final String PAY_MONTH = "pay_month";
    static final String CATEGORY = "category";
    static final Set<String> EVERY_ROLE = Set.of();
    static final Set<String> SUPERVISORS = Set.of("MANAGER", "HRBP", "ADMIN");
    static final Set<String> HR = Set.of("HRBP", "ADMIN");
    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;

    private HrReadTools() {
    }

    static ToolDef define(ToolSchema schema, Sensitivity sensitivity, Set<String> roles, ToolHandler handler) {
        var metadata = new ToolMeta(true, false, false, ReplayPolicy.SAFE, sensitivity, roles, Set.of(),
                DeferLoading.AUTO, ToolMeta.DEFAULT_INVALID_ARGUMENT_LIMIT);
        return new ToolDef(schema, metadata, handler);
    }

    static ToolSchema schema(String toolName, String description, String... fields) {
        var schema = JSON.objectNode().put("type", "object").put("additionalProperties", false);
        var properties = schema.putObject("properties");
        for (String field : fields) {
            var property = properties.putObject(field).put("type", "string").put("minLength", 1);
            switch (field) {
                case START_DATE, END_DATE, WORK_DATE -> property.put("pattern", "^[0-9]{4}-[0-9]{2}-[0-9]{2}$");
                case PAY_MONTH -> property.put("pattern", "^[0-9]{4}-(0[1-9]|1[0-2])$");
                case QUERY -> property.put("maxLength", 300);
                default -> property.put("maxLength", 64);
            }
        }
        return new ToolSchema(toolName, description, schema);
    }

    static ToolSchema requiring(ToolSchema definition, String field) {
        var schema = (ObjectNode) definition.inputSchema();
        schema.putArray("required").add(field);
        return new ToolSchema(definition.name(), definition.description(), schema);
    }

    static ToolResult result(JsonNode data) {
        return new ToolResult(data.toString(), Trust.UNTRUSTED, null);
    }

    static String target(ToolInvocation invocation) {
        return invocation.arguments().path(TARGET).asText(invocation.actor().rlzyId());
    }

    static JsonNode fetch(HrmsGateway gateway, ReadOperation operation, ToolInvocation invocation) {
        return gateway.read(new HrmsGateway.ReadRequest(invocation.actor().rlzyId(), operation,
                target(invocation), invocation.arguments()));
    }

    static ToolDef read(HrmsGateway gateway, ReadOperation operation, ToolSchema schema,
                        Sensitivity sensitivity, Set<String> roles) {
        return define(schema, sensitivity, roles, invocation -> result(fetch(gateway, operation, invocation)));
    }
}
