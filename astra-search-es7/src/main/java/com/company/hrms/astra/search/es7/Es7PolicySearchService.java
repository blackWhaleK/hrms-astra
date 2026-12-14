package com.company.hrms.astra.search.es7;

import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.spi.model.EmbeddingAdapter;

import java.util.List;
import java.util.Objects;

/** 为应用提供制度切块写入与角色受控检索。实例可共享，仅混合模式持有向量端口。 */
public final class Es7PolicySearchService {
    private final Es7VectorStore store;
    private final EmbeddingAdapter embeddings;

    public Es7PolicySearchService(Es7VectorStore store) {
        this.store = Objects.requireNonNull(store);
        this.embeddings = null;
    }

    public Es7PolicySearchService(Es7VectorStore store, EmbeddingAdapter embeddings) {
        this.store = Objects.requireNonNull(store);
        this.embeddings = Objects.requireNonNull(embeddings);
    }

    public void indexChunks(List<PolicyChunk> chunks) {
        var batch = SpiChecks.list(chunks, "chunks");
        if (batch.isEmpty()) {
            return;
        }
        write(batch, null);
    }

    public void replaceDocument(String docId, List<PolicyChunk> chunks) {
        SpiChecks.text(docId, "docId");
        var batch = SpiChecks.list(chunks, "chunks");
        SpiChecks.require(!batch.isEmpty() && batch.stream().allMatch(chunk -> chunk.document().docId().equals(docId)),
                "chunks.docId");
        write(batch, docId);
    }

    private void write(List<PolicyChunk> batch, String replaceDocId) {
        SpiChecks.names(batch.stream().map(PolicyChunk::chunkId).toList(), "chunkIds");
        List<float[]> vectors = List.of();
        if (embeddings != null) {
            vectors = embeddings.embedAll(batch.stream().map(PolicyChunk::content).toList());
            SpiChecks.require(vectors != null && vectors.size() == batch.size(), "embeddings");
        }
        store.upsertAll(batch, vectors, replaceDocId);
    }

    public List<PolicySearchHit> search(PolicySearchRequest request) {
        Objects.requireNonNull(request);
        if (embeddings == null) {
            return store.search(request);
        }
        return store.search(request, embeddings.embed(request.text()));
    }
}
