package com.company.hrms.astra.model.springai;

import com.company.hrms.astra.spi.model.EmbeddingAdapter;
import com.company.hrms.astra.spi.model.ModelAdapter;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SpringAiAdapterAutoConfigurationTest {

    @Test
    void discoversTheAdaptersWithConfiguredModels() {
        try (var context = testContext()) {
            context.refresh();
            assertThat(context.getBean(ModelAdapter.class)).isInstanceOf(SpringAiModelAdapter.class);
            assertThat(context.getBean(EmbeddingAdapter.class)).isInstanceOf(SpringAiEmbeddingAdapter.class);
            assertThat(context.getBeansOfType(ChatMemory.class)).isEmpty();
        }
    }

    @Test
    void backsOffWhenTheEmbeddingPortAlreadyHasAnImplementation() {
        try (var context = testContext()) {
            EmbeddingAdapter custom = text -> new float[]{1.0f};
            context.registerBean(EmbeddingAdapter.class, () -> custom);
            context.refresh();
            assertThat(context.getBean(EmbeddingAdapter.class)).isSameAs(custom);
            assertThat(context.getBeansOfType(SpringAiEmbeddingAdapter.class)).isEmpty();
        }
    }

    private static AnnotationConfigApplicationContext testContext() {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", Map.of(
                "spring.ai.openai.api-key", "local-test-key",
                "spring.ai.openai.base-url", "http://127.0.0.1"
        )));
        context.register(TestApplication.class);
        return context;
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class TestApplication {
    }
}
