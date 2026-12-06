package com.company.hrms.astra.model.springai;

import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.spi.model.EmbeddingAdapter;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.openai.OpenAiEmbeddingModel;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** 线程安全的文本向量模型适配器，使用已配置的 OpenAI 兼容 Embedding 模型。 */
public final class SpringAiEmbeddingAdapter implements EmbeddingAdapter {
    // Spring AI 1.1 的 OpenAI 接口拒绝超过此数量的单批输入。
    private static final int MAX_INPUTS_PER_REQUEST = 2048;

    private final OpenAiEmbeddingModel model;

    public SpringAiEmbeddingAdapter(OpenAiEmbeddingModel model) {
        this.model = Objects.requireNonNull(model);
    }

    @Override
    public float[] embed(String text) {
        SpiChecks.text(text, "text");
        return embedAll(List.of(text)).get(0);
    }

    @Override
    public List<float[]> embedAll(List<String> texts) {
        var input = SpiChecks.list(texts, "texts");
        input.forEach(text -> SpiChecks.text(text, "text"));
        var output = new ArrayList<float[]>(input.size());
        for (int start = 0; start < input.size();) {
            int end = start + Math.min(MAX_INPUTS_PER_REQUEST, input.size() - start);
            var batch = input.subList(start, end);
            output.addAll(SpringAiFailures.invoke(SpringAiFailures.EMBEDDING, () -> vectors(batch)));
            start = end;
        }
        return List.copyOf(output);
    }

    private List<float[]> vectors(List<String> batch) {
        var response = model.call(new EmbeddingRequest(batch, null));
        if (response == null || response.getResults().size() != batch.size()) {
            throw SpringAiFailures.invalidResponse(SpringAiFailures.EMBEDDING, "向量模型返回数量与请求不一致");
        }
        // 网关可按不同次序发送结果，按索引复原才能保证向量写入对应的制度切块。
        var ordered = new float[batch.size()][];
        for (var result : response.getResults()) {
            Integer index = result.getIndex();
            if (index == null || index < 0 || index >= ordered.length || ordered[index] != null) {
                throw SpringAiFailures.invalidResponse(SpringAiFailures.EMBEDDING, "向量模型返回了无效或重复索引");
            }
            ordered[index] = checkedVector(result.getOutput());
        }
        return List.of(ordered);
    }

    private static float[] checkedVector(float[] vector) {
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
