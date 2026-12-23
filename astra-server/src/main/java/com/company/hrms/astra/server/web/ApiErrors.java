package com.company.hrms.astra.server.web;

import com.company.hrms.astra.core.SessionRuntime;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.server.identity.RlzyIdentityFilter;
import com.company.hrms.astra.server.admin.AdminCatalog;
import com.company.hrms.astra.store.db.approval.DbApprovalStore;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.List;
import java.util.Map;

import static com.company.hrms.astra.server.session.SessionViews.TRACE_FAULT_SEQ;

/** 将服务错误映射到固定文案，只记录可信关联字段。线程安全。 */
@RestControllerAdvice
public final class ApiErrors {
    private static final Logger LOG = LoggerFactory.getLogger(ApiErrors.class);

    @ExceptionHandler(AstraException.class)
    public ResponseEntity<Failure> business(AstraException failure, HttpServletRequest request) {
        ErrorCode code = failure.code();
        if (code == ErrorCode.E_RELATION && failure.detail().containsKey(SessionRuntime.INVALID_MODEL_PROVIDER)) {
            return ResponseEntity.badRequest().body(report(request, code, "模型档位不存在或未启用"));
        }
        if (failure.detail().get(DbApprovalStore.BLOCKED_TOOLS) instanceof List<?> blocked) {
            var report = report(request, code, "无状态 MCP 不支持本地写入或交互提问工具 " + blocked);
            return ResponseEntity.badRequest().body(new Failure(code, report.message(), report.traceId(),
                    Map.of(DbApprovalStore.BLOCKED_TOOLS, blocked)));
        }
        Object gaps = failure.detail().get(DbApprovalStore.COVERAGE_DETAIL);
        if (gaps != null) {
            var report = report(request, code, "外部写工具缺少审批兜底规则");
            return ResponseEntity.status(HttpStatus.CONFLICT).body(new Failure(report.code(), report.message(),
                    report.traceId(), Map.of(DbApprovalStore.COVERAGE_DETAIL, gaps)));
        }
        if (failure.detail().containsKey(DbApprovalStore.MISSING_RESOURCE)) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(report(request, code, "审批配置不存在"));
        }
        if (failure.detail().containsKey(AdminCatalog.MISSING)) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(report(request, code, "管理资源不存在"));
        }
        if (failure.detail().containsKey(AdminCatalog.STALE)) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(report(request, code, "配置已更新，请刷新后重试"));
        }
        var status = switch (code) {
            case E_RELATION, E_UNKNOWN_EVENT -> HttpStatus.BAD_REQUEST;
            case E_FORBIDDEN, E_DATA_SCOPE -> HttpStatus.FORBIDDEN;
            case E_VERIFICATION_REQUIRED, E_LEDGER_INTEGRITY -> HttpStatus.CONFLICT;
            case E_QUOTA -> HttpStatus.PAYLOAD_TOO_LARGE;
            case E_SEAM_MISSING -> HttpStatus.SERVICE_UNAVAILABLE;
        };
        var message = switch (code) {
            case E_RELATION, E_UNKNOWN_EVENT -> "请求参数或会话状态无效";
            case E_FORBIDDEN, E_DATA_SCOPE -> "当前身份无权访问该资源";
            case E_VERIFICATION_REQUIRED -> "当前操作需要核验";
            case E_LEDGER_INTEGRITY -> "会话数据完整性校验失败";
            case E_QUOTA -> "文件大小或工作区配额超限";
            case E_SEAM_MISSING -> "服务暂不可用";
        };
        var report = report(request, code, message);
        if (code == ErrorCode.E_LEDGER_INTEGRITY && failure.detail().get(TRACE_FAULT_SEQ) instanceof Long seq) {
            report = new Failure(report.code(), report.message(), report.traceId(), Map.of(TRACE_FAULT_SEQ, seq));
        }
        return ResponseEntity.status(status).body(report);
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Failure> oversized(HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                .body(report(request, ErrorCode.E_QUOTA, "文件大小或工作区配额超限"));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, ServletRequestBindingException.class,
            MissingServletRequestPartException.class,
            MethodArgumentTypeMismatchException.class})
    public ResponseEntity<Failure> invalid(HttpServletRequest request) {
        return ResponseEntity.badRequest().body(report(request, ErrorCode.E_RELATION, "请求参数无效"));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<Failure> missing(HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(report(request, ErrorCode.E_RELATION, "请求资源不存在"));
    }

    @ExceptionHandler(AsyncRequestNotUsableException.class)
    public void streamDisconnected(HttpServletRequest request) {
        report(request, ErrorCode.E_SEAM_MISSING, "流式连接已断开");
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Failure> unexpected(HttpServletRequest request) {
        return ResponseEntity.internalServerError()
                .body(report(request, ErrorCode.E_SEAM_MISSING, "服务暂不可用"));
    }

    public static Failure report(HttpServletRequest request, ErrorCode code, String message) {
        String trace = (String) request.getAttribute(RlzyIdentityFilter.TRACE_ID);
        Object variables = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        Object session = variables instanceof Map<?, ?> values ? values.get("id") : null;
        var identity = RlzyIdentityFilter.identity(request);
        String rlzyId = identity == null ? "-" : identity.actor().rlzyId();
        LOG.info("apiFailure code={} sessionKey={} rlzyId={} traceId={}", code, safeIdentifier(session),
                safeIdentifier(rlzyId), trace);
        return new Failure(code, message, trace, Map.of());
    }

    private static String safeIdentifier(Object value) {
        return value instanceof String text && text.matches("[A-Za-z0-9_-]{1,64}") ? text : "-";
    }

    /** 统一错误响应，避免向客户端传递底层异常、请求正文或敏感参数。 */
    public record Failure(ErrorCode code, String message, String traceId,
                          @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, Object> detail) {
    }
}
