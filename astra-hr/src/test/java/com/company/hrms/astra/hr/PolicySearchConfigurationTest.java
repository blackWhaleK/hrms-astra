package com.company.hrms.astra.hr;

import com.company.hrms.astra.hr.config.HrRuntimeAutoConfiguration;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.search.es7.Es7PolicySearchService;
import com.company.hrms.astra.search.es7.Es7RetrievalMode;
import com.company.hrms.astra.spi.model.EmbeddingAdapter;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PolicySearchConfigurationTest {
    @Test
    void rejectsUnknownModeInsteadOfSilentlyFallingBack() {
        try (var index = new HrTestIndex(); var context = context(index, "unknown")) {
            assertThatThrownBy(context::refresh).hasRootCauseInstanceOf(AstraException.class)
                    .hasStackTraceContaining("astra.es7.retrieval-mode 仅支持 bm25 或 hybrid");
        }
    }

    @Test
    void rejectsHybridWithoutAnEmbeddingAdapterAtStartup() {
        try (var index = new HrTestIndex(); var context = context(index, "hybrid")) {
            assertThatThrownBy(context::refresh).hasRootCauseInstanceOf(AstraException.class)
                    .hasStackTraceContaining("astra.es7.retrieval-mode=hybrid 需要可用的 EmbeddingAdapter");
        }
    }

    @Test
    void bm25DoesNotResolveEvenAnAvailableLazyEmbeddingAdapter() {
        try (var index = new HrTestIndex(); var context = context(index, "bm25")) {
            context.registerBean(EmbeddingAdapter.class, () -> {
                throw new AssertionError("纯文本检索不应初始化向量网关");
            }, bean -> bean.setLazyInit(true));
            context.refresh();
            assertThat(context.getBean(Es7PolicySearchService.class)).isNotNull();
        }
    }

    private static AnnotationConfigApplicationContext context(HrTestIndex index, String mode) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", Map.of(
                Es7RetrievalMode.PROPERTY, mode, "astra.es7.index-alias", index.settings.alias(),
                "astra.es7.embedding-dims", index.settings.dimensions())));
        context.registerBean(ElasticsearchOperations.class, () -> index.operations);
        context.register(HrRuntimeAutoConfiguration.class);
        return context;
    }
}
