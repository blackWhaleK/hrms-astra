package com.company.hrms.astra.hr.http;

import com.company.hrms.astra.hr.security.FieldMask;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.spi.SpiChecks;
import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.regex.Pattern;

record HttpResponseProjection(JsonPointer response, List<FieldMask.Rule> masks) {
    private static final Pattern SEGMENT = Pattern.compile("\\G(?:\\.([A-Za-z_][A-Za-z0-9_-]*)|\\[(0|[1-9][0-9]{0,8})])");
    private static final Pattern MASK = Pattern.compile("[A-Za-z_][A-Za-z0-9_-]*(?:\\.[A-Za-z_][A-Za-z0-9_-]*)*");
    private static final int MAX_PATH_LENGTH = 512;

    static HttpResponseProjection from(HttpToolSpec spec) {
        var masks = spec.maskFields().entrySet().stream().sorted(java.util.Map.Entry.comparingByKey())
                .map(entry -> rule(entry.getKey(), entry.getValue())).toList();
        return new HttpResponseProjection(pointer(spec.responseJsonPath()), masks);
    }

    JsonNode apply(JsonNode document) {
        var selected = document.at(response);
        if (selected.isMissingNode()) {
            throw new AstraException(ErrorCode.E_RELATION, "HTTP 工具响应缺少配置的结果字段");
        }
        return FieldMask.apply(selected, masks, false);
    }

    private static FieldMask.Rule rule(String path, FieldMask.Kind kind) {
        String fields = path.startsWith("$.") ? path.substring(2) : path;
        SpiChecks.require(fields.length() <= MAX_PATH_LENGTH && MASK.matcher(fields).matches(), "httpSpec.maskFields");
        return new FieldMask.Rule(List.of(fields.split("\\.")), kind);
    }

    private static JsonPointer pointer(String path) {
        SpiChecks.require(path.startsWith("$") && path.length() <= MAX_PATH_LENGTH, "httpSpec.responseJsonPath");
        var matcher = SEGMENT.matcher(path).region(1, path.length());
        var pointer = new StringBuilder();
        int end = 1;
        while (matcher.find()) {
            pointer.append('/').append(matcher.group(1) == null ? matcher.group(2) : matcher.group(1));
            end = matcher.end();
        }
        SpiChecks.require(end == path.length(), "httpSpec.responseJsonPath");
        return JsonPointer.compile(pointer.toString());
    }
}
