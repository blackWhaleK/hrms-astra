package com.company.hrms.astra.search.es7;

import com.fasterxml.jackson.databind.JsonNode;
import org.apache.http.HttpRequestInterceptor;
import org.apache.http.impl.nio.client.HttpAsyncClientBuilder;
import org.elasticsearch.client.RestClientBuilder;
import org.springframework.boot.autoconfigure.data.elasticsearch.ElasticsearchDataAutoConfiguration;
import org.springframework.boot.autoconfigure.elasticsearch.ElasticsearchClientAutoConfiguration;
import org.springframework.boot.autoconfigure.elasticsearch.ElasticsearchRestClientAutoConfiguration;
import org.springframework.boot.autoconfigure.elasticsearch.RestClientBuilderCustomizer;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

final class Es7TestIndex implements AutoCloseable {
    private final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
    final ElasticsearchOperations operations;
    final Map<String, String> headers = new ConcurrentHashMap<>();

    private static final String DEFAULT_URL = "http://localhost:9200";

    final RestClient client;
    final Es7IndexSettings settings = new Es7IndexSettings("astra_it_" + UUID.randomUUID().toString().replace("-", ""), 2);

    Es7TestIndex() {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(10));
        String url = System.getenv().getOrDefault("ASTRA_ES7_IT_URL", DEFAULT_URL);
        context.getEnvironment().getPropertySources().addFirst(
                new MapPropertySource("test", Map.of("spring.elasticsearch.uris", url)));
        context.register(Es7ClientConfiguration.class, ElasticsearchRestClientAutoConfiguration.class,
                ElasticsearchClientAutoConfiguration.class, ElasticsearchDataAutoConfiguration.class);
        context.registerBean("wireProbe", RestClientBuilderCustomizer.class, () -> new RestClientBuilderCustomizer() {
            @Override
            public void customize(RestClientBuilder builder) {
                builder.setRequestConfigCallback(config -> config.setSocketTimeout(10000));
            }

            @Override
            public void customize(HttpAsyncClientBuilder builder) {
                builder.addInterceptorLast((HttpRequestInterceptor) (request, state) -> {
                    String path = request.getRequestLine().getUri().split("[?]", 2)[0];
                    String operation = path.substring(path.lastIndexOf('/') + 1);
                    if (request.containsHeader("Content-Type")) {
                        headers.put(operation, request.getFirstHeader("Content-Type").getValue());
                        headers.put(operation + ".accept", request.getFirstHeader("Accept").getValue());
                    }
                });
            }
        });
        context.refresh();
        operations = context.getBean(ElasticsearchOperations.class);
        client = RestClient.builder().baseUrl(url).requestFactory(factory).build();
    }

    Es7VectorStore open() {
        return new Es7VectorStore(operations, settings);
    }

    JsonNode source(String chunkId) {
        return client.get().uri("/{name}/_source/{id}", settings.alias(), chunkId)
                .retrieve().body(JsonNode.class);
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
        } finally {
            context.close();
        }
    }
}
