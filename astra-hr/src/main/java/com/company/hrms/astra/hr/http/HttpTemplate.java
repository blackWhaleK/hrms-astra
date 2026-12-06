package com.company.hrms.astra.hr.http;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.spi.tool.ToolInvocation;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class HttpTemplate {
    private static final Pattern VARIABLE = Pattern.compile("\\{\\{((?:actor|args)\\.[A-Za-z_][A-Za-z0-9_.]*)}}");
    private static final Pattern FIELD = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;

    private HttpTemplate() {
    }

    static void validate(String template, JsonNode schema) {
        int end = 0;
        Matcher variables = VARIABLE.matcher(template);
        while (variables.find()) {
            requireLiteral(template.substring(end, variables.start()));
            validateVariable(variables.group(1), schema);
            end = variables.end();
        }
        requireLiteral(template.substring(end));
    }

    private static void requireLiteral(String value) {
        SpiChecks.require(!value.contains("{{") && !value.contains("}}"), "httpSpec.template");
    }

    private static void validateVariable(String variable, JsonNode schema) {
        String[] path = variable.split("\\.", -1);
        if ("actor".equals(path[0])) {
            SpiChecks.require(path.length == 2 && switch (path[1]) {
                case "rlzyId", "name", "deptId", "deptName" -> true;
                default -> false;
            }, "httpSpec.template.actor");
            return;
        }
        for (int i = 1; i < path.length; i++) {
            SpiChecks.require(FIELD.matcher(path[i]).matches(), "httpSpec.template.args");
            schema = schema.path("properties").path(path[i]);
            SpiChecks.require(!schema.isMissingNode(), "httpSpec.template.args");
        }
    }

    static String render(String template, ToolInvocation invocation) {
        var text = new StringBuilder();
        Matcher variables = VARIABLE.matcher(template);
        while (variables.find()) {
            JsonNode value = resolve(variables.group(1), invocation);
            if (!value.isValueNode() || value.isNull()) {
                throw invalidParameter();
            }
            variables.appendReplacement(text, Matcher.quoteReplacement(value.asText()));
        }
        return variables.appendTail(text).toString();
    }

    static void validateBody(JsonNode template, JsonNode schema) {
        if (template.isTextual()) {
            validate(template.textValue(), schema);
        } else if (template.isContainerNode()) {
            template.forEach(child -> validateBody(child, schema));
        }
    }

    static JsonNode renderBody(JsonNode template, ToolInvocation invocation) {
        if (template.isTextual()) {
            Matcher variable = VARIABLE.matcher(template.textValue());
            return variable.matches() ? resolve(variable.group(1), invocation).deepCopy()
                    : JSON.textNode(render(template.textValue(), invocation));
        }
        if (template.isArray()) {
            var result = JSON.arrayNode();
            template.forEach(value -> result.add(renderBody(value, invocation)));
            return result;
        }
        if (template.isObject()) {
            var result = JSON.objectNode();
            template.fields().forEachRemaining(field -> result.set(field.getKey(), renderBody(field.getValue(), invocation)));
            return result;
        }
        return template.deepCopy();
    }

    private static JsonNode resolve(String variable, ToolInvocation invocation) {
        String[] path = variable.split("\\.");
        JsonNode value;
        if ("actor".equals(path[0])) {
            var actor = invocation.actor();
            value = JSON.textNode(switch (path[1]) {
                case "rlzyId" -> actor.rlzyId();
                case "name" -> actor.name();
                case "deptId" -> actor.deptId();
                case "deptName" -> actor.deptName();
                default -> throw invalidParameter();
            });
        } else {
            value = invocation.arguments();
            for (int index = 1; index < path.length; index++) {
                value = value.path(path[index]);
            }
        }
        if (value == null || value.isMissingNode()) {
            throw invalidParameter();
        }
        return value;
    }

    private static AstraException invalidParameter() {
        return new AstraException(ErrorCode.E_RELATION, "HTTP 工具模板缺少有效参数", Map.of());
    }
}
