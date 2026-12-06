package com.company.hrms.astra.spi.model;

import com.company.hrms.astra.spi.SpiChecks;

import java.util.List;

/** 文本向量生成端口。调用者可独立使用返回的向量，批量结果与输入一一对应且顺序相同。 */
@FunctionalInterface
public interface EmbeddingAdapter {

    float[] embed(String text);

    default List<float[]> embedAll(List<String> texts) {
        var input = SpiChecks.list(texts, "texts");
        input.forEach(text -> SpiChecks.text(text, "text"));
        return input.stream().map(this::embed).toList();
    }
}
