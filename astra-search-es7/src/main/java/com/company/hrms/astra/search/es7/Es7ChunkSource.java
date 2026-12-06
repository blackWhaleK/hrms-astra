package com.company.hrms.astra.search.es7;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import static com.company.hrms.astra.search.es7.Es7Fields.*;
import static com.company.hrms.astra.search.es7.Es7Requests.text;

final class Es7ChunkSource {
    private Es7ChunkSource() {
    }

    static ObjectNode document(PolicyChunk chunk, float[] vector) {
        var document = chunk.document();
        var source = JsonNodeFactory.instance.objectNode().put(CHUNK_ID, chunk.chunkId())
                .put(DOC_ID, document.docId()).put(DOC_TITLE, document.title())
                .put(CATEGORY, document.category()).put(VISIBILITY, document.visibility().name())
                .put(VERSION, document.version()).put(SECTION_PATH, chunk.sectionPath()).put(CONTENT, chunk.content());
        var embedding = source.putArray(EMBEDDING);
        for (float coordinate : vector) {
            embedding.add(coordinate);
        }
        return source;
    }

    static PolicyChunk read(JsonNode hit, Es7PolicyQueries.Access access) {
        var source = hit.path("_source");
        String category = text(source, CATEGORY);
        String visibility = text(source, VISIBILITY);
        access.requireVisible(visibility, category);
        String chunkId = text(source, CHUNK_ID);
        Es7Requests.require(chunkId.equals(text(hit, "_id")), "ES7 制度切块标识不匹配");
        var document = new PolicyDocument(text(source, DOC_ID), text(source, DOC_TITLE), category,
                PolicyDocument.Visibility.valueOf(visibility), text(source, VERSION));
        return new PolicyChunk(chunkId, document, text(source, SECTION_PATH), text(source, CONTENT));
    }
}
