package com.company.hrms.astra.search.es7;

import com.company.hrms.astra.spi.SpiChecks;

/** 向模型提供制度内容、引用元数据和当前检索模式的原始 BM25 分数或 RRF 融合分数。 */
public record PolicySearchHit(PolicyChunk chunk, double score) {
    static final int RESULT_LIMIT = 5;

    public PolicySearchHit {
        SpiChecks.require(chunk != null, "chunk");
        SpiChecks.require(Double.isFinite(score) && score > 0, "score");
    }
}
