package com.company.hrms.astra.server.identity;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.server.web.ApiErrors;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

/** API 接入身份过滤。只接受可信接入层透传的人事标识，并为当前请求绑定解析结果。 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public final class RlzyIdentityFilter extends OncePerRequestFilter {
    public static final String TRACE_ID = RlzyIdentityFilter.class.getName() + ".traceId";
    private static final String ADMIN_PREFIX = "/api/v1/admin/";
    private static final String ADMIN_ROLE = "ADMIN";
    private static final String IDENTITY = RlzyIdentityFilter.class.getName() + ".identity";

    private final IdentityDirectory directory;
    private final ObjectMapper json;
    private final Settings settings;
    private final boolean mcpEnabled;
    private final String mcpEndpoint;

    public RlzyIdentityFilter(IdentityDirectory directory, ObjectMapper json,
                              @Value("${astra.identity.header-name}") String header,
                              @Value("${astra.identity.param-name}") String parameter,
                              @Value("${astra.identity.signature-verification-enabled:false}") boolean requireSignature,
                              @Value("${astra.mcp.enabled:true}") boolean mcpEnabled,
                              @Value("${spring.ai.mcp.server.enabled:true}") boolean serverEnabled,
                              @Value("${astra.mcp.endpoint}") String mcpEndpoint) {
        this.mcpEnabled = mcpEnabled && serverEnabled;
        this.mcpEndpoint = mcpEndpoint;
        this.directory = directory;
        this.json = json;
        settings = new Settings(header, parameter, requireSignature);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getServletPath();
        boolean mcpRequest = mcpEnabled && (path.equals(mcpEndpoint) || path.startsWith(mcpEndpoint + "/"));
        return !path.startsWith("/api/v1/") && !mcpRequest;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String trace = UUID.randomUUID().toString();
        request.setAttribute(TRACE_ID, trace);
        response.setHeader("X-Trace-Id", trace);
        if (settings.requireSignature()) {
            // §7.1 预留签名校验，启用配置时拒绝降级为无签名访问。
            reject(request, response, HttpStatus.SERVICE_UNAVAILABLE, ErrorCode.E_SEAM_MISSING, "身份签名校验不可用");
            return;
        }

        if (HttpMethod.GET.matches(request.getMethod())
                && DevelopmentIdentities.BOOTSTRAP_PATH.equals(request.getServletPath())) {
            // 裸入口还没有人员标识，自举权限由端点按开关和 mock 模式共同校验。
            chain.doFilter(request, response);
            return;
        }

        String candidate = request.getHeader(settings.header());
        if (candidate == null) {
            candidate = request.getParameter(settings.parameter());
        }
        IdentityDirectory.Identity resolved;
        try {
            resolved = resolve(candidate);
        } catch (AstraException failure) {
            reject(request, response, HttpStatus.SERVICE_UNAVAILABLE, failure.code(), "身份目录暂不可用");
            return;
        } catch (RuntimeException failure) {
            reject(request, response, HttpStatus.SERVICE_UNAVAILABLE, ErrorCode.E_SEAM_MISSING, "身份目录暂不可用");
            return;
        }
        if (resolved == null) {
            reject(request, response, HttpStatus.UNAUTHORIZED, ErrorCode.E_FORBIDDEN, "缺少有效的人员身份");
            return;
        }
        request.setAttribute(IDENTITY, resolved);
        if (request.getServletPath().startsWith("/api/v1/files")) {
            // 文件正文与目录属于当前身份，代理和浏览器都不能复用其他身份的响应。
            response.setHeader("Cache-Control", "no-store");
        }
        if (request.getServletPath().startsWith(ADMIN_PREFIX) && !resolved.actor().roles().contains(ADMIN_ROLE)) {
            // 管理端授权以过滤器从可信身份目录解析出的角色为准。
            reject(request, response, HttpStatus.FORBIDDEN, ErrorCode.E_FORBIDDEN, "当前身份无权操作管理资源");
            return;
        }
        chain.doFilter(request, response);
    }

    private IdentityDirectory.Identity resolve(String candidate) {
        if (candidate == null || candidate.isBlank() || candidate.length() > 64
                || candidate.chars().anyMatch(Character::isISOControl)) {
            return null;
        }
        return directory.find(candidate.strip()).orElse(null);
    }

    private void reject(HttpServletRequest request, HttpServletResponse response, HttpStatus status, ErrorCode code,
                        String message) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        json.writeValue(response.getOutputStream(), ApiErrors.report(request, code, message));
    }

    public static IdentityDirectory.Identity identity(HttpServletRequest request) {
        return (IdentityDirectory.Identity) request.getAttribute(IDENTITY);
    }

    public static IdentityDirectory.Identity requireIdentity(HttpServletRequest request) {
        var identity = identity(request);
        if (identity == null) {
            throw new AstraException(ErrorCode.E_FORBIDDEN, "身份不可用");
        }
        return identity;
    }

    private record Settings(String header, String parameter, boolean requireSignature) {
    }
}
