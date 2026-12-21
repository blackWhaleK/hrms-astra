package com.company.hrms.astra.hr.http;

import com.company.hrms.astra.hr.security.FieldMask;
import com.company.hrms.astra.spi.SpiChecks;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.Map;

/** 可持久化的声明式 HTTP 配置。路径和模板由执行器在绑定修订时预检。 */
public record HttpToolSpec(
        String method,
        String pathTemplate,
        Map<String, String> queryMap,
        JsonNode bodyTemplate,
        String responseJsonPath,
        Map<String, FieldMask.Kind> maskFields,
        String summaryTemplate
) {
    public HttpToolSpec {
        SpiChecks.text(method, "httpSpec.method");
        SpiChecks.text(pathTemplate, "httpSpec.pathTemplate");
        queryMap = queryMap == null ? Map.of() : Map.copyOf(queryMap);
        bodyTemplate = bodyTemplate == null ? null : SpiChecks.json(bodyTemplate, "httpSpec.bodyTemplate");
        responseJsonPath = responseJsonPath == null ? "$" : responseJsonPath;
        maskFields = maskFields == null ? Map.of() : Map.copyOf(maskFields);
    }

    @Override
    public JsonNode bodyTemplate() {
        return bodyTemplate == null ? null : bodyTemplate.deepCopy();
    }
}
