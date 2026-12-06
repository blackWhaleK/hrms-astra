package com.company.hrms.astra.model.springai;

import com.company.hrms.astra.spi.SpiChecks;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.openai.OpenAiEmbeddingModel;

import java.util.List;
import java.util.Objects;

/** 线程安全的文本向量模型适配器，使用已配置的 OpenAI 兼容 Embedding 模型。 */
public final class SpringAiEmbeddingAdapter {
    private final OpenAiEmbeddingModel model;

    public SpringAiEmbeddingAdapter(OpenAiEmbeddingModel model) {
        this.model = Objects.requireNonNull(model);
    }

    public float[] embed(String text) {
        SpiChecks.text(text, "text");
        var request = new EmbeddingRequest(List.of(text), null);
        return SpringAiFailures.invoke(SpringAiFailures.EMBEDDING, () -> vector(request));
    }

    private float[] vector(EmbeddingRequest request) {
        var response = model.call(request);
        if (response == null || response.getResults().size() != 1) {
            throw SpringAiFailures.invalidResponse(SpringAiFailures.EMBEDDING, "向量模型未返回单条结果");
        }
        float[] vector = response.getResult().getOutput();
        if (vector == null || vector.length == 0) {
            throw SpringAiFailures.invalidResponse(SpringAiFailures.EMBEDDING, "向量模型返回了空向量");
        }
        for (float coordinate : vector) {
            if (!Float.isFinite(coordinate)) {
                throw SpringAiFailures.invalidResponse(SpringAiFailures.EMBEDDING, "向量模型返回了非有限数值");
            }
        }
        return vector.clone();
    }
}
