package com.company.hrms.astra.search.es7;

import com.company.hrms.astra.spi.SpiChecks;

/** 可作为模型引用的不可变制度切块。重索引同一切块时沿用其稳定标识。 */
public record PolicyChunk(String chunkId, PolicyDocument document, String sectionPath, String content) {
    public PolicyChunk {
        SpiChecks.text(chunkId, "chunkId");
        SpiChecks.require(document != null, "document");
        SpiChecks.text(sectionPath, "sectionPath");
        SpiChecks.text(content, "content");
    }
}
