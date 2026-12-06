package com.company.hrms.astra.search.es7;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.UUID;

final class Es7TestIndex implements AutoCloseable {
    private static final String DEFAULT_URL = "http://localhost:9200";

    final RestClient client;
    final Es7IndexSettings settings = new Es7IndexSettings("astra_it_" + UUID.randomUUID().toString().replace("-", ""), 2);

    Es7TestIndex() {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(10));
        String url = System.getenv().getOrDefault("ASTRA_ES7_IT_URL", DEFAULT_URL);
        client = RestClient.builder().baseUrl(url).requestFactory(factory).build();
    }

    Es7VectorStore open() {
        return new Es7VectorStore(client, settings);
    }

    long count() {
        return client.get().uri("/{name}/_count", settings.alias()).retrieve()
                .body(JsonNode.class).path("count").longValue();
    }

    @Override
    public void close() {
        try {
            // 删除本用例生成的精确物理索引，ES 自动移除它对应的测试别名。
            client.delete().uri("/{name}", settings.physicalIndex()).retrieve().toBodilessEntity();
        } catch (HttpClientErrorException.NotFound absent) {
            // 用例可能在创建索引前结束。
        }
    }
}
