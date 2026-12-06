package com.company.hrms.astra.search.es7;

import com.company.hrms.astra.spi.SpiChecks;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 可共享的 ES7 制度存储。构造时初始化并验证索引，运行阶段统一经别名读写。 */
public final class Es7VectorStore {
    private static final MediaType NDJSON = MediaType.parseMediaType("application/x-ndjson");

    private final RestClient client;
    private final Es7IndexSettings settings;
    private final String analyzer;

    public Es7VectorStore(RestClient client, int dimensions) {
        this(client, new Es7IndexSettings(Es7IndexSettings.DEFAULT_ALIAS, dimensions));
    }

    public Es7VectorStore(RestClient client, Es7IndexSettings settings) {
        this.client = Objects.requireNonNull(client);
        this.settings = Objects.requireNonNull(settings);
        analyzer = new Es7IndexInitializer(client, settings).initialize();
    }

    public String analyzer() {
        return analyzer;
    }

    void upsertAll(List<PolicyChunk> chunks, List<float[]> vectors) {
        SpiChecks.require(vectors != null && vectors.size() == chunks.size(), "embeddings");
        if (chunks.isEmpty()) {
            return;
        }
        var entries = bulkBody(chunks, vectors);
        Es7Requests.call("bulk-upsert", () -> {
            var response = client.post().uri(builder -> builder.pathSegment(settings.alias(), "_bulk")
                            .queryParam("require_alias", true).queryParam("refresh", "wait_for").build())
                    // 明确使用 UTF-8 编码，避免字符串消息转换器损坏制度正文的中文分词。
                    .contentType(NDJSON).body(entries.getBytes(StandardCharsets.UTF_8)).retrieve().body(JsonNode.class);
            validateBulk(response, chunks.size());
            return response;
        });
    }

    List<PolicySearchHit> search(PolicySearchRequest request, float[] vector) {
        Es7Vectors.validate(vector, settings.dimensions());
        var access = Es7PolicyQueries.Access.from(request);
        var vectorHits = recall(Es7PolicyQueries.vector(access, vector), access);
        var keywordHits = recall(Es7PolicyQueries.keywords(access, request.text()), access);
        return Es7ReciprocalRankFusion.rank(vectorHits, keywordHits);
    }

    void removeDocument(String docId) {
        var query = Map.of("query", Map.of("term", Map.of(Es7Fields.DOC_ID, docId)));
        var response = Es7Requests.call("delete-document-chunks", () -> client.post()
                .uri(builder -> builder.pathSegment(settings.alias(), "_delete_by_query")
                        .queryParam("refresh", true).build())
                .contentType(MediaType.APPLICATION_JSON).body(query).retrieve().body(JsonNode.class));
        var body = Es7Requests.body(response);
        Es7Requests.require(body.path("failures").isArray() && body.path("failures").isEmpty()
                        && !body.path("timed_out").asBoolean(true) && body.path("version_conflicts").asInt(-1) == 0,
                "ES7 制度旧切块清理未完成");
    }

    private List<PolicyChunk> recall(Map<String, Object> query, Es7PolicyQueries.Access access) {
        var response = Es7Requests.call("search", () -> client.post()
                .uri(builder -> builder.pathSegment(settings.alias(), "_search")
                        .queryParam("allow_partial_search_results", false).build())
                .contentType(MediaType.APPLICATION_JSON).body(query).retrieve().body(JsonNode.class));
        var body = Es7Requests.body(response);
        var hits = body.path("hits").path("hits");
        Es7Requests.require(hits.isArray() && !body.path("timed_out").asBoolean(), "ES7 返回了不完整的召回结果");
        var chunks = new ArrayList<PolicyChunk>(hits.size());
        for (var hit : hits) {
            chunks.add(Es7ChunkSource.read(hit, access));
        }
        return chunks;
    }

    private String bulkBody(List<PolicyChunk> chunks, List<float[]> vectors) {
        var request = new StringBuilder();
        for (int index = 0; index < chunks.size(); index++) {
            var chunk = chunks.get(index);
            float[] vector = vectors.get(index);
            Es7Vectors.validate(vector, settings.dimensions());
            // 先验证并编码整批向量，再发请求。相同切块 ID 允许在部分失败后幂等重试。
            var action = JsonNodeFactory.instance.objectNode();
            action.putObject("index").put("_id", chunk.chunkId());
            request.append(action).append('\n').append(Es7ChunkSource.document(chunk, vector)).append('\n');
        }
        return request.toString();
    }

    private static void validateBulk(JsonNode response, int expected) {
        var body = Es7Requests.body(response);
        var items = body.path("items");
        Es7Requests.require(items.isArray() && items.size() == expected
                        && body.path("errors").isBoolean() && !body.path("errors").asBoolean(),
                "ES7 制度切块批量写入失败或结果不完整");
    }
}
