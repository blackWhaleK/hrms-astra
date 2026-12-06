package com.company.hrms.astra.store.pg;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import org.mybatis.spring.MyBatisSystemException;

import java.util.function.Supplier;

final class PgValues {
    static final String ACTIVE_SESSION = "ACTIVE";

    private PgValues() {
    }

    static void require(boolean condition, String message) {
        if (!condition) {
            throw new AstraException(ErrorCode.E_RELATION, message);
        }
    }

    static <T> T executeMapper(Supplier<T> query) {
        try {
            return query.get();
        } catch (MyBatisSystemException wrapped) {
            // JSONB 编解码的业务错误在 MyBatis 反射层被包装，恢复原错误码和 cause。
            for (Throwable cause = wrapped.getCause(); cause != null; cause = cause.getCause()) {
                if (cause instanceof AstraException astra) {
                    throw astra;
                }
            }
            throw wrapped;
        }
    }
}
