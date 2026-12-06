package com.company.hrms.astra.search.es7;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.company.hrms.astra.search.es7.Es7Fields.EMBEDDING;
import static com.company.hrms.astra.search.es7.Es7Requests.body;
import static com.company.hrms.astra.search.es7.Es7Requests.require;

final class Es7IndexInitializer {
    private static final String ANALYZER = "analyzer";
    private static final String TYPE = "type";
    private static final String DIMENSIONS = "dims";
    private static final String WRITE_INDEX = "is_write_index";
    private static final String DENSE_VECTOR = "dense_vector";
    private static final List<String> ANALYZERS = List.of("ik_max_word", "smartcn", "standard");

    private final RestClient client;
    private final Es7IndexSettings settings;

    Es7IndexInitializer(RestClient client, Es7IndexSettings settings) {
        this.client = client;
        this.settings = settings;
    }

    String initialize() {
        return Es7Requests.call("initialize", this::ensureIndex);
    }

    private String ensureIndex() {
        var root = body(client.get().uri("/").retrieve().body(JsonNode.class));
        require(Es7Requests.text(root.path("version"), "number").startsWith("7."), "制度索引需要 Elasticsearch 7.x");

        var alias = getIfPresent("/_alias/{name}", settings.alias());
        if (alias != null) {
            validateAlias(alias);
            return validateMapping(mapping());
        }
        String analyzer = ensurePhysicalIndex();
        ensureWriteAlias();
        return analyzer;
    }

    private String ensurePhysicalIndex() {
        var existing = mapping();
        if (existing == null) {
            createIndex(detectAnalyzer());
            existing = mapping();
        }
        return validateMapping(existing);
    }

    private void createIndex(String analyzer) {
        var properties = new LinkedHashMap<String, Object>();
        Es7Fields.KEYWORDS.forEach(field -> properties.put(field, Map.of(TYPE, "keyword")));
        Es7Fields.TEXTS.forEach(field -> properties.put(field, Map.of(TYPE, "text", ANALYZER, analyzer)));
        properties.put(EMBEDDING, Map.of(TYPE, DENSE_VECTOR, DIMENSIONS, settings.dimensions()));

        // 将物理索引和别名一并创建，避免正常新建路径有索引可见但别名缺失的间隙。
        var request = Map.of("mappings", Map.of("dynamic", "strict", "properties", properties),
                "aliases", Map.of(settings.alias(), Map.of(WRITE_INDEX, true)));
        try {
            var reply = client.put().uri("/{index}", settings.physicalIndex()).contentType(MediaType.APPLICATION_JSON)
                    .body(request).retrieve().body(JsonNode.class);
            requireAcknowledged(reply);
        } catch (RestClientResponseException failure) {
            if (failure.getStatusCode().value() != HttpStatus.BAD_REQUEST.value()
                    || !Es7Requests.error(failure).path(TYPE).asText().equals("resource_already_exists_exception")) {
                throw failure;
            }
            // 另一实例已创建时，调用者重新读取实际映射和别名后再接受。
        }
    }

    private String detectAnalyzer() {
        for (String analyzer : ANALYZERS) {
            try {
                var analyzed = client.post().uri("/_analyze").contentType(MediaType.APPLICATION_JSON)
                        .body(Map.of(ANALYZER, analyzer, "text", "人力资源制度"))
                        .retrieve().body(JsonNode.class);
                require(body(analyzed).path("tokens").isArray(), "ES7 分词探测响应缺少 tokens");
                return analyzer;
            } catch (RestClientResponseException failure) {
                if (!analyzerMissing(failure, analyzer)) {
                    throw failure;
                }
            }
        }
        throw new AstraException(ErrorCode.E_SEAM_MISSING, "ES7 未找到可用分词器");
    }

    private static boolean analyzerMissing(RestClientResponseException failure, String analyzer) {
        if (failure.getStatusCode().value() != HttpStatus.BAD_REQUEST.value()) {
            return false;
        }
        var error = Es7Requests.error(failure);
        String reason = error.path("reason").asText();
        return error.path(TYPE).asText().equals("illegal_argument_exception")
                && (reason.contains("failed to find global analyzer [" + analyzer + "]")
                    || reason.contains("unknown analyzer [" + analyzer + "]"));
    }

    private void ensureWriteAlias() {
        var alias = getIfPresent("/_alias/{name}", settings.alias());
        if (alias == null) {
            var request = Map.of("actions", List.of(Map.of("add", Map.of(
                    "index", settings.physicalIndex(), "alias", settings.alias(), WRITE_INDEX, true))));
            var reply = client.post().uri("/_aliases").contentType(MediaType.APPLICATION_JSON)
                    .body(request).retrieve().body(JsonNode.class);
            requireAcknowledged(reply);
            alias = getIfPresent("/_alias/{name}", settings.alias());
        }
        validateAlias(alias);
    }

    private void validateAlias(JsonNode alias) {
        require(alias != null && alias.size() == 1, "ES7 制度别名须指向一个物理索引");
        var config = alias.path(settings.physicalIndex()).path("aliases").path(settings.alias());
        require(config.isObject() && (!config.has(WRITE_INDEX) || config.path(WRITE_INDEX).asBoolean()),
                "ES7 制度别名与预期写索引不匹配");
    }

    private String validateMapping(JsonNode mapping) {
        require(mapping != null, "ES7 制度物理索引不存在");
        var fields = mapping.path(settings.physicalIndex()).path("mappings").path("properties");
        var embedding = fields.path(EMBEDDING);
        require(DENSE_VECTOR.equals(embedding.path(TYPE).asText())
                        && embedding.path(DIMENSIONS).asInt() == settings.dimensions(),
                "ES7 制度索引的向量映射与配置不匹配");

        String analyzer = fields.path(Es7Fields.DOC_TITLE).path(ANALYZER).asText();
        require(ANALYZERS.contains(analyzer), "ES7 制度索引的分词配置无效");
        for (String field : Es7Fields.TEXTS) {
            require("text".equals(fields.path(field).path(TYPE).asText())
                            && analyzer.equals(fields.path(field).path(ANALYZER).asText()),
                    "ES7 制度索引的文本映射不匹配");
        }
        for (String field : Es7Fields.KEYWORDS) {
            require("keyword".equals(fields.path(field).path(TYPE).asText()),
                    "ES7 制度索引的筛选字段映射不匹配");
        }
        return analyzer;
    }

    private JsonNode mapping() {
        return getIfPresent("/{name}/_mapping", settings.physicalIndex());
    }

    private JsonNode getIfPresent(String path, String name) {
        try {
            return body(client.get().uri(path, name).retrieve().body(JsonNode.class));
        } catch (RestClientResponseException failure) {
            if (failure.getStatusCode().value() == HttpStatus.NOT_FOUND.value()) {
                return null;
            }
            throw failure;
        }
    }

    private static void requireAcknowledged(JsonNode response) {
        require(body(response).path("acknowledged").asBoolean(), "ES7 未确认制度索引或别名操作");
    }
}
