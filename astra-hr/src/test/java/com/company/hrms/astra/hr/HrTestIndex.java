package com.company.hrms.astra.hr;

import com.company.hrms.astra.search.es7.Es7IndexSettings;
import com.company.hrms.astra.search.es7.Es7PolicySearchService;
import com.company.hrms.astra.search.es7.Es7VectorStore;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.web.client.RestClient;

import java.util.UUID;

final class HrTestIndex implements AutoCloseable {
    private final RestClient client = RestClient.create(
            System.getenv().getOrDefault("ASTRA_ES7_IT_URL", "http://localhost:9200"));
    private final Es7IndexSettings settings = new Es7IndexSettings(
            "astra_hr_it_" + UUID.randomUUID().toString().replace("-", ""), 2);

    Es7PolicySearchService service() {
        return new Es7PolicySearchService(new Es7VectorStore(client, settings), text -> new float[]{1.0f, 0.0f});
    }

    long count() {
        return client.get().uri("/{index}/_count", settings.alias()).retrieve()
                .body(JsonNode.class).path("count").asLong();
    }

    @Override
    public void close() {
        client.delete().uri("/{index}", settings.physicalIndex()).retrieve()
                .onStatus(status -> status.value() == 404, (request, response) -> { })
                .toBodilessEntity();
    }
}
