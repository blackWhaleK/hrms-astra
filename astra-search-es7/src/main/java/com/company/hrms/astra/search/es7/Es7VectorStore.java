package com.company.hrms.astra.search.es7;

import co.elastic.clients.elasticsearch._types.Refresh;
import co.elastic.clients.elasticsearch.core.BulkRequest;
import com.company.hrms.astra.spi.SpiChecks;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.springframework.data.elasticsearch.client.elc.ElasticsearchTemplate;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.data.elasticsearch.core.document.Document;
import org.springframework.data.elasticsearch.core.mapping.IndexCoordinates;
import org.springframework.data.elasticsearch.core.query.DeleteQuery;
import org.springframework.data.elasticsearch.core.query.StringQuery;

import java.util.ArrayList;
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

    void upsertAll(List<PolicyChunk> chunks, List<float[]> vectors) {
        SpiChecks.require(vectors != null && vectors.size() == chunks.size(), "embeddings");
        if (chunks.isEmpty()) {
            return;
        }
        // Spring BulkOptions 未暴露 require_alias，使用 Template 回调防止别名缺失时误建同名索引。
        var request = new BulkRequest.Builder().index(settings.alias()).requireAlias(true).refresh(Refresh.WaitFor);
        for (int index = 0; index < chunks.size(); index++) {
            var chunk = chunks.get(index);
            float[] vector = vectors.get(index);
            Es7Vectors.validate(vector, settings.dimensions());
            var source = Es7ChunkSource.document(chunk, vector);
            request.operations(op -> op.index(i -> i.id(chunk.chunkId()).document(source)));
        }
        var reply = Es7Requests.call("bulk-upsert", () -> template.execute(client -> client.bulk(request.build())));
        Es7Requests.require(!reply.errors() && reply.items().size() == chunks.size(), "ES7 制度切块写入不完整");
    }

    List<PolicySearchHit> search(PolicySearchRequest request, float[] vector) {
        Es7Vectors.validate(vector, settings.dimensions());
        var access = Es7PolicyQueries.Access.from(request);
        var vectorHits = recall(Es7PolicyQueries.vector(access, vector), access);
        var keywordHits = recall(Es7PolicyQueries.keywords(access, request.text()), access);
        return Es7ReciprocalRankFusion.rank(vectorHits, keywordHits);
    }

    void removeDocument(String docId) {
        var query = DeleteQuery.builder(Es7PolicyQueries.document(docId)).withRefresh(true).build();
        var reply = Es7Requests.call("delete-document-chunks", () -> template.delete(query, Document.class, alias));
        Es7Requests.require(!reply.getTimedOut() && reply.getFailures().isEmpty()
                        && reply.getSearchFailures().isEmpty() && reply.getVersionConflicts() == 0,
                "ES7 制度旧切块清理未完成");
    }

    private List<PolicyChunk> recall(StringQuery query, Es7PolicyQueries.Access access) {
        var hits = Es7Requests.call("search", () -> template.search(query, Document.class, alias));
        var shards = hits.getSearchShardStatistics();
        Es7Requests.require(shards != null && shards.getFailed().intValue() == 0, "ES7 召回分片不完整");
        var chunks = new ArrayList<PolicyChunk>();
        for (var hit : hits) {
            chunks.add(Es7ChunkSource.read(hit.getId(), JSON.valueToTree(hit.getContent()), access));
        }
        return chunks;
    }
}
