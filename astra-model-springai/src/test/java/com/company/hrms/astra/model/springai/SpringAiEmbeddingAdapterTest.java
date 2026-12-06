package com.company.hrms.astra.model.springai;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static com.company.hrms.astra.model.springai.OpenAiTestServer.EMBEDDINGS_PATH;
import static com.company.hrms.astra.model.springai.OpenAiTestServer.Reply;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SpringAiEmbeddingAdapterTest {

    @Test
    void usesConfiguredModelAndReturnsTheGatewayVector() throws IOException {
        var reply = Reply.json("""
                {"object":"list","model":"test-embedding","data":[{"object":"embedding","index":0,
                "embedding":[0.25,-0.5,0.75]}],"usage":{"prompt_tokens":2,"total_tokens":2}}
                """);
        try (var server = new OpenAiTestServer(EMBEDDINGS_PATH, reply)) {
            var adapter = new SpringAiEmbeddingAdapter(server.embedding("test-embedding"));
            assertThat(adapter.embed("请假制度")).containsExactly(0.25f, -0.5f, 0.75f);
            assertThat(server.request().path("model").asText()).isEqualTo("test-embedding");
            assertThat(server.request().at("/input/0").asText()).isEqualTo("请假制度");
        }
    }

    @Test
    void sendsABatchAndRestoresGatewayVectorsToInputOrder() throws IOException {
        var reply = Reply.json("""
                {"data":[{"index":1,"embedding":[0.5]},{"index":0,"embedding":[0.25]}]}
                """);
        try (var server = new OpenAiTestServer(EMBEDDINGS_PATH, reply)) {
            var adapter = new SpringAiEmbeddingAdapter(server.embedding("test-embedding"));
            assertThat(adapter.embedAll(List.of())).isEmpty();
            assertThat(server.request()).isNull();
            var vectors = adapter.embedAll(List.of("第一节", "第二节"));
            assertThat(vectors).hasSize(2);
            assertThat(vectors.get(0)).containsExactly(0.25f);
            assertThat(vectors.get(1)).containsExactly(0.5f);
            assertThat(server.request().path("input").toString()).isEqualTo("[\"第一节\",\"第二节\"]");
        }
    }

    @Test
    void rejectsDuplicateBatchIndices() throws IOException {
        var reply = Reply.json("""
                {"data":[{"index":0,"embedding":[0.25]},{"index":0,"embedding":[0.5]}]}
                """);
        try (var server = new OpenAiTestServer(EMBEDDINGS_PATH, reply)) {
            var adapter = new SpringAiEmbeddingAdapter(server.embedding("test-embedding"));
            assertThatThrownBy(() -> adapter.embedAll(List.of("第一节", "第二节")))
                    .isInstanceOfSatisfying(AstraException.class,
                            failure -> assertThat(failure.code()).isEqualTo(ErrorCode.E_RELATION));
        }
    }

    @Test
    void mapsMissingVectorsToInvalidResponse() throws IOException {
        try (var server = new OpenAiTestServer(EMBEDDINGS_PATH, Reply.json("{\"data\":[]}"))) {
            var adapter = new SpringAiEmbeddingAdapter(server.embedding("test-embedding"));
            assertThatThrownBy(() -> adapter.embed("制度")).isInstanceOfSatisfying(AstraException.class,
                    failure -> assertThat(failure.code()).isEqualTo(ErrorCode.E_RELATION));
        }
    }

    @Test
    void mapsEmbeddingGatewayFailureWithItsOriginalCause() throws IOException {
        try (var server = new OpenAiTestServer(EMBEDDINGS_PATH, Reply.error(401, "{\"error\":\"unavailable\"}"))) {
            var adapter = new SpringAiEmbeddingAdapter(server.embedding("test-embedding"));
            assertThatThrownBy(() -> adapter.embed("制度")).isInstanceOfSatisfying(AstraException.class, failure -> {
                assertThat(failure.code()).isEqualTo(ErrorCode.E_SEAM_MISSING);
                assertThat(failure.getCause()).isNotNull();
                assertThat(failure.detail()).containsEntry("operation", "embedding");
            });
        }
    }
}
