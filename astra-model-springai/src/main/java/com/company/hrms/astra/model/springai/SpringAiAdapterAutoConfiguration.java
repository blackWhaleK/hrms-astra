package com.company.hrms.astra.model.springai;

import com.company.hrms.astra.spi.model.EmbeddingAdapter;
import com.company.hrms.astra.spi.model.ModelAdapter;
import org.springframework.ai.model.openai.autoconfigure.OpenAiChatAutoConfiguration;
import org.springframework.ai.model.openai.autoconfigure.OpenAiEmbeddingAutoConfiguration;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

/** 将 Astra 模型端口接入由 Spring AI 配置的 OpenAI 兼容模型。 */
@AutoConfiguration(after = {OpenAiChatAutoConfiguration.class, OpenAiEmbeddingAutoConfiguration.class})
public class SpringAiAdapterAutoConfiguration {

    @Bean
    @ConditionalOnProperty("astra.llm.default-provider")
    @ConditionalOnMissingBean(ModelAdapter.class)
    RoutingModelAdapter routingModelAdapter(Environment environment) {
        return new RoutingModelAdapter(environment);
    }

    @Bean
    @ConditionalOnBean(OpenAiChatModel.class)
    @ConditionalOnMissingBean(ModelAdapter.class)
    SpringAiModelAdapter springAiModelAdapter(OpenAiChatModel model) {
        return new SpringAiModelAdapter(model);
    }

    @Bean
    @ConditionalOnBean(OpenAiEmbeddingModel.class)
    @ConditionalOnMissingBean(EmbeddingAdapter.class)
    SpringAiEmbeddingAdapter springAiEmbeddingAdapter(OpenAiEmbeddingModel model) {
        return new SpringAiEmbeddingAdapter(model);
    }
}
