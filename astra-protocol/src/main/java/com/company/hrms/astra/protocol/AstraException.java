package com.company.hrms.astra.protocol;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** 可预期的业务拒绝，携带稳定错误码与可安全返回的结构化详情。 */
public final class AstraException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final ErrorCode code;
    private final Map<String, Object> detail;

    public AstraException(ErrorCode code, String message) {
        this(code, message, null);
    }

    public AstraException(ErrorCode code, String message, Map<String, Object> detail) {
        this(code, message, detail, null);
    }

    public AstraException(ErrorCode code, String message, Map<String, Object> detail, Throwable cause) {
        super(Objects.requireNonNull(message, "message"), cause);
        this.code = Objects.requireNonNull(code, "code");
        this.detail = snapshot(detail);
    }

    public ErrorCode code() {
        return code;
    }

    public Map<String, Object> detail() {
        return detail;
    }

    private static Map<String, Object> snapshot(Map<String, Object> detail) {
        if (detail == null) {
            return Map.of();
        }
        Map<String, Object> copy = new LinkedHashMap<>(detail);
        copy.keySet().forEach(key -> Objects.requireNonNull(key, "detail key"));
        return Collections.unmodifiableMap(copy);
    }
}
