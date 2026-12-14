package com.company.hrms.astra.search.es7;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;

/** 制度检索的启动配置。未指定时使用纯文本检索，显式错误配置禁止静默降级。 */
public enum Es7RetrievalMode {
    BM25, HYBRID;

    public static final String PROPERTY = "astra.es7.retrieval-mode";

    public static Es7RetrievalMode parse(String value) {
        if (value == null) {
            return BM25;
        }
        for (var mode : values()) {
            if (mode.name().equalsIgnoreCase(value.strip())) {
                return mode;
            }
        }
        throw new AstraException(ErrorCode.E_RELATION, PROPERTY + " 仅支持 bm25 或 hybrid");
    }
}
