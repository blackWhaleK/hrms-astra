package com.company.hrms.astra.hr;

import com.company.hrms.astra.search.es7.Es7ClientConfiguration;
import com.company.hrms.astra.search.es7.Es7IndexSettings;
import com.company.hrms.astra.search.es7.Es7PolicySearchService;
import com.company.hrms.astra.search.es7.Es7VectorStore;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.boot.autoconfigure.data.elasticsearch.ElasticsearchDataAutoConfiguration;
import org.springframework.boot.autoconfigure.elasticsearch.ElasticsearchClientAutoConfiguration;
import org.springframework.boot.autoconfigure.elasticsearch.ElasticsearchRestClientAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.web.client.RestClient;

import java.util.Map;
import java.util.UUID;

final class HrTestIndex implements AutoCloseable {
    private final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
    final ElasticsearchOperations operations;

    private final RestClient client;

    HrTestIndex() {
        String url = System.getenv().getOrDefault("ASTRA_ES7_IT_URL", "http://localhost:9200");
        client = RestClient.create(url);
        context.getEnvironment().getPropertySources().addFirst(
                new MapPropertySource("test", Map.of("spring.elasticsearch.uris", url)));
        context.register(Es7ClientConfiguration.class, ElasticsearchRestClientAutoConfiguration.class,
                ElasticsearchClientAutoConfiguration.class, ElasticsearchDataAutoConfiguration.class);
        context.refresh();
        operations = context.getBean(ElasticsearchOperations.class);
    }

    private final Es7IndexSettings settings = new Es7IndexSettings(
            "astra_hr_it_" + UUID.randomUUID().toString().replace("-", ""), 2);

    Es7PolicySearchService service() {
        return new Es7PolicySearchService(new Es7VectorStore(operations, settings), text -> new float[]{1.0f, 0.0f});
    }

    long count() {
        return client.get().uri("/{index}/_count", settings.alias()).retrieve()
                .body(JsonNode.class).path("count").asLong();
    }

    @Override
    public void close() {
        context.close();
        client.delete().uri("/{index}", settings.physicalIndex()).retrieve()
                .onStatus(status -> status.value() == 404, (request, response) -> { })
                .toBodilessEntity();
    }
}
