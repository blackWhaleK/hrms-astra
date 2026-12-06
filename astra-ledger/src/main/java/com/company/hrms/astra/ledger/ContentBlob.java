package com.company.hrms.astra.ledger;

import com.company.hrms.astra.protocol.JcsCanonicalizer;
import com.company.hrms.astra.protocol.Sha256;
import com.fasterxml.jackson.databind.JsonNode;

/** Trace 使用的不可变内容寻址快照，键为规范化 JSON 的 SHA-256。 */
public record ContentBlob(Kind kind, JsonNode payload) {
    public ContentBlob {
        LedgerFields.require(kind != null && payload != null && payload.isArray(), "Trace 内容快照必须为数组");
        payload = payload.deepCopy();
    }

    @Override
    public JsonNode payload() {
        return payload.deepCopy();
    }

    public String sha256() {
        return Sha256.hex(JcsCanonicalizer.canonicalize(payload));
    }

    /** 对应 content_blobs 存储的两类模型请求快照。 */
    public enum Kind {
        PROMPT_SECTIONS,
        TOOL_SCHEMAS
    }
}
