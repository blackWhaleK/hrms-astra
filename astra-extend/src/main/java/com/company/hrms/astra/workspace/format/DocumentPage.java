package com.company.hrms.astra.workspace.format;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.spi.tool.ToolMeta;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;

/** 单次分页累积器。仅保留本页，预算耗尽后继续计数以提供准确的下一页位置。 */
final class DocumentPage {
    static final int DEFAULT_LIMIT = 200;
    private static final int MAX_LIMIT = 500;
    private static final int METADATA_RESERVE = 2048;
    private final int offset;
    private final int limit;
    private final ArrayNode content = JsonNodeFactory.instance.arrayNode();
    private int remaining = ToolMeta.DEFAULT_OUTPUT_MAX_BYTES - METADATA_RESERVE;
    private int total;
    private int last;

    DocumentPage(JsonNode args) {
        offset = args.path("offset").asInt(1);
        limit = args.path("limit").asInt(DEFAULT_LIMIT);
        require(offset > 0 && limit > 0 && limit <= MAX_LIMIT);
        last = offset - 1;
    }

    static void require(boolean condition) {
        if (!condition) {
            throw new AstraException(ErrorCode.E_RELATION, "文档格式或分页参数无效");
        }
    }

    void add(int index, JsonNode value) {
        total = index;
        if (index < offset || content.size() >= limit || remaining <= 0) {
            return;
        }
        int size = value.toString().getBytes(StandardCharsets.UTF_8).length + 1;
        if (size > remaining && !content.isEmpty()) {
            remaining = 0;
            return;
        }
        content.add(value);
        remaining -= size;
        last = index;
    }

    ObjectNode result(int totalUnits) {
        total = Math.max(totalUnits, total);
        var result = JsonNodeFactory.instance.objectNode().put("totalUnits", total).put("hasMore", last < total);
        result.putObject("range").put("start", offset).put("end", last);
        if (last < total) {
            result.put("nextOffset", last + 1);
        } else {
            result.putNull("nextOffset");
        }
        result.set("content", content);
        return result;
    }
}
