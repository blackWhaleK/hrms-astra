package com.company.hrms.astra.search.es7;

import co.elastic.clients.elasticsearch._types.Refresh;
import co.elastic.clients.elasticsearch.core.BulkRequest;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.springframework.data.elasticsearch.client.elc.ElasticsearchTemplate;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.data.elasticsearch.core.SearchHit;
import org.springframework.data.elasticsearch.core.SearchHits;
import org.springframework.data.elasticsearch.core.document.Document;
import org.springframework.data.elasticsearch.core.mapping.IndexCoordinates;
import org.springframework.data.elasticsearch.core.query.DeleteQuery;
import org.springframework.data.elasticsearch.core.query.StringQuery;

import java.util.List;
import java.util.Objects;

/** 可共享的 ES7 制度存储。构造时初始化并验证索引，运行阶段统一经别名读写。 */
public final class Es7VectorStore {
    private static final JsonMapper JSON = new JsonMapper();
    private final ElasticsearchTemplate template;
    private final Es7IndexSettings settings;
    private final IndexCoordinates alias;
    private final String analyzer;

    public Es7VectorStore(ElasticsearchOperations operations, Es7IndexSettings settings) {
        this.template = (ElasticsearchTemplate) Objects.requireNonNull(operations);
        this.settings = Objects.requireNonNull(settings);
        alias = IndexCoordinates.of(settings.alias());
        analyzer = new Es7IndexInitializer(template, settings).initialize();
    }

    public String analyzer() {
        return analyzer;
    }

    void upsertAll(List<PolicyChunk> chunks, List<float[]> vectors, String replaceDocId) {
        // Spring BulkOptions 未暴露 require_alias，使用 Template 回调防止别名缺失时误建同名索引。
        var request = new BulkRequest.Builder().index(settings.alias()).requireAlias(true).refresh(Refresh.WaitFor);
        for (int index = 0; index < chunks.size(); index++) {
            var chunk = chunks.get(index);
            var source = Es7ChunkSource.document(chunk);
            if (!vectors.isEmpty()) {
                float[] vector = vectors.get(index);
                Es7Vectors.validate(vector, settings.dimensions());
                Es7ChunkSource.addEmbedding(source, vector);
            }
            request.operations(op -> op.index(i -> i.id(chunk.chunkId()).document(source)));
        }
        // 整批校验通过才清理旧版本，防止无效向量导致旧切块丢失。
        if (replaceDocId != null) {
            removeDocument(replaceDocId);
        }
        var reply = Es7Requests.call("bulk-upsert", () -> template.execute(client -> client.bulk(request.build())));
        Es7Requests.require(!reply.errors() && reply.items().size() == chunks.size(), "ES7 制度切块写入不完整");
    }

    List<PolicySearchHit> search(PolicySearchRequest request) {
        var access = Es7PolicyQueries.Access.from(request);
        var query = Es7PolicyQueries.keywords(access, request.text(), PolicySearchHit.RESULT_LIMIT);
        return recall(query).stream()
                .map(hit -> new PolicySearchHit(read(hit, access), hit.getScore()))
                .toList();
    }

    List<PolicySearchHit> search(PolicySearchRequest request, float[] vector) {
        Es7Vectors.validate(vector, settings.dimensions());
        var access = Es7PolicyQueries.Access.from(request);
        var vectorQuery = Es7PolicyQueries.vector(access, vector);
        var keywords = Es7PolicyQueries.keywords(access, request.text(), Es7PolicyQueries.HYBRID_RECALL_SIZE);
        return Es7ReciprocalRankFusion.rank(chunks(vectorQuery, access), chunks(keywords, access));
    }

    private void removeDocument(String docId) {
        var query = DeleteQuery.builder(Es7PolicyQueries.document(docId)).withRefresh(true).build();
        var reply = Es7Requests.call("delete-document-chunks", () -> template.delete(query, Document.class, alias));
        Es7Requests.require(!reply.getTimedOut() && reply.getFailures().isEmpty()
                        && reply.getSearchFailures().isEmpty() && reply.getVersionConflicts() == 0,
                "ES7 制度旧切块清理未完成");
    }

    private List<PolicyChunk> chunks(StringQuery query, Es7PolicyQueries.Access access) {
        return recall(query).stream().map(hit -> read(hit, access)).toList();
    }

    private PolicyChunk read(SearchHit<Document> hit, Es7PolicyQueries.Access access) {
        return Es7ChunkSource.read(hit.getId(), JSON.valueToTree(hit.getContent()), access);
    }

    private SearchHits<Document> recall(StringQuery query) {
        var hits = Es7Requests.call("search", () -> template.search(query, Document.class, alias));
        var shards = hits.getSearchShardStatistics();
        Es7Requests.require(shards != null && shards.getFailed().intValue() == 0, "ES7 召回分片不完整");
        return hits;
    }
}
