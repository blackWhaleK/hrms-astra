package com.company.hrms.astra.model.springai;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;

import java.util.Map;
import java.util.function.Supplier;

final class SpringAiFailures {
    static final String CHAT = "chat";
    static final String EMBEDDING = "embedding";
    private static final String OPERATION = "operation";

    private SpringAiFailures() {
    }

    static <T> T invoke(String operation, Supplier<T> exchange) {
        try {
            return exchange.get();
        } catch (AstraException failure) {
            throw failure;
        } catch (RuntimeException cause) {
            // 对外诊断只保留操作类型。原异常保留在 cause 中供内部排查。
            throw new AstraException(ErrorCode.E_SEAM_MISSING, "模型网关调用失败", Map.of(OPERATION, operation), cause);
        }
    }

    static AstraException invalidResponse(String operation, String message) {
        return new AstraException(ErrorCode.E_RELATION, message, Map.of(OPERATION, operation));
    }
}
