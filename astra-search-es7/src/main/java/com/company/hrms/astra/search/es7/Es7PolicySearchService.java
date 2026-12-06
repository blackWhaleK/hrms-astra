package com.company.hrms.astra.search.es7;

import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.spi.model.EmbeddingAdapter;

import java.util.List;
import java.util.Objects;

/** 为应用提供制度切块写入与角色受控检索。共享实例由底层的 ES 客户端和向量端口支持。 */
public final class Es7PolicySearchService {
    private final Es7VectorStore store;
    private final EmbeddingAdapter embeddings;

    public Es7PolicySearchService(Es7VectorStore store, EmbeddingAdapter embeddings) {
        this.store = Objects.requireNonNull(store);
        this.embeddings = Objects.requireNonNull(embeddings);
    }

    public void indexChunks(List<PolicyChunk> chunks) {
        var batch = SpiChecks.list(chunks, "chunks");
        if (batch.isEmpty()) {
            return;
        }
        SpiChecks.names(batch.stream().map(PolicyChunk::chunkId).toList(), "chunkIds");
        store.upsertAll(batch, embeddings.embedAll(batch.stream().map(PolicyChunk::content).toList()));
    }

    public void replaceDocument(String docId, List<PolicyChunk> chunks) {
        SpiChecks.text(docId, "docId");
        var batch = SpiChecks.list(chunks, "chunks");
        SpiChecks.require(!batch.isEmpty() && batch.stream().allMatch(chunk -> chunk.document().docId().equals(docId)),
                "chunks.docId");
        SpiChecks.names(batch.stream().map(PolicyChunk::chunkId).toList(), "chunkIds");
        var vectors = embeddings.embedAll(batch.stream().map(PolicyChunk::content).toList());
        // 先移除旧引用，避免权限收紧后的旧版本继续被召回。
        store.removeDocument(docId);
        store.upsertAll(batch, vectors);
    }

    public List<PolicySearchHit> search(PolicySearchRequest request) {
        Objects.requireNonNull(request);
        return store.search(request, embeddings.embed(request.text()));
    }
}
