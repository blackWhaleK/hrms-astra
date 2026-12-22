package com.company.hrms.astra.hr.http;

import com.company.hrms.astra.core.ToolGate;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.protocol.Trust;
import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.spi.tool.Sensitivity;
import com.company.hrms.astra.spi.tool.ToolDef;
import com.company.hrms.astra.spi.tool.ToolInvocation;
import com.company.hrms.astra.spi.tool.ToolMeta;
import com.company.hrms.astra.spi.tool.ToolResult;
import com.company.hrms.astra.spi.tool.ToolSchema;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 构造和绑定受控 HRMS HTTP 工具，实例与已绑定工具可共享，写操作沿用运行时提供的幂等键。 */
public final class DeclarativeHttpToolExecutor {
    private static final String PREFIX = "ext_hr_";
    private static final String IDENTITY_HEADER = "X-Rlzy-Id";
    private static final String IDEMPOTENCY_HEADER = "Idempotency-Key";
    private static final int MAX_RESPONSE_BYTES = 1024 * 1024;
    private static final JsonMapper JSON = JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private final HrmsHttpTarget target;
    private final RestClient client;
    private final List<String> testPathPrefixes;

    public DeclarativeHttpToolExecutor(URI base, Set<String> allowedHosts, Duration timeout) {
        this(base, allowedHosts, timeout, List.of());
    }

    public DeclarativeHttpToolExecutor(URI base, Set<String> allowedHosts, Duration timeout, List<String> testPathPrefixes) {
        target = new HrmsHttpTarget(base, allowedHosts);
        this.testPathPrefixes = SpiChecks.list(testPathPrefixes, "hrms.testPathPrefixes").stream()
                .map(HrmsHttpTarget::testPathPrefix).toList();
        // 无论上游返回何种 Location，客户端都不会向第二个地址发出请求。
        var transport = HttpClient.newBuilder().connectTimeout(timeout)
                .followRedirects(HttpClient.Redirect.NEVER).build();
        var factory = new JdkClientHttpRequestFactory(transport);
        factory.setReadTimeout(timeout);
        client = RestClient.builder().requestFactory(factory).build();
    }

    public ToolDef bind(ToolSchema schema, ToolMeta meta, HttpToolSpec spec) {
        var plan = compile(schema, meta, spec);
        return new ToolDef(schema, meta, invocation -> {
            // 沿用运行时副作用标识，确保同一写操作重试时下游能够幂等去重。
            if (meta.outward() && invocation.effectId() == null) {
                throw new AstraException(ErrorCode.E_FORBIDDEN, "声明式外部写工具缺少副作用标识");
            }
            return execute(plan, render(plan, invocation), invocation);
        });
    }

    public Trial test(ToolDef definition, HttpToolSpec spec, ToolInvocation sample) {
        var meta = definition.meta();
        var plan = compile(definition.schema(), meta, spec);
        if (plan.method() == HttpMethod.GET && meta.readOnly() && !meta.outward()
                && !ToolGate.visible(definition, sample.actor())) {
            throw new AstraException(ErrorCode.E_FORBIDDEN, "工具对当前试调身份不可用");
        }
        ToolGate.validate(definition.schema(), sample.arguments().toString());
        var rendered = render(plan, sample);
        if (plan.method() != HttpMethod.GET || !meta.readOnly() || meta.outward()) {
            // 写操作只组装请求供检查。试调入口永远不会进入 HTTP 传输。
            return new Trial("OFFLINE", rendered.uri().getRawPath(), rendered.uri().getRawQuery(),
                    rendered.body(), plan.summary() == null ? null : HttpTemplate.render(plan.summary(), sample), null);
        }
        if (!target.allowsTestPath(rendered.uri(), testPathPrefixes)) {
            throw new AstraException(ErrorCode.E_FORBIDDEN, "该路由未获准在线试调");
        }
        var result = execute(plan, rendered, sample);
        return new Trial("ONLINE", null, null, null, null, result.summaryText());
    }

    /** 离线模板渲染或经过正式响应投影后的在线试调结果。 */
    public record Trial(String mode, String path, String query, JsonNode body, String summary, String projectedResult) {
    }

    private Plan compile(ToolSchema schema, ToolMeta meta, HttpToolSpec spec) {
        SpiChecks.require(schema.name().startsWith(PREFIX) && schema.name().length() > PREFIX.length(), "toolName");
        HttpMethod method = method(spec.method());
        if (meta.effectKind() == ToolMeta.EffectKind.INTERACTIVE || meta.destructive() || meta.sensitivity() == Sensitivity.L4
                || (!meta.readOnly() && (!meta.outward() || !HttpMethod.POST.equals(method)))) {
            throw new AstraException(ErrorCode.E_FORBIDDEN, "声明式外部写工具必须使用非破坏性 POST 和 L1 至 L3 元数据");
        }
        JsonNode body = spec.bodyTemplate();
        var inputSchema = schema.inputSchema();
        if (body != null && !body.isNull()) {
            SpiChecks.require(HttpMethod.POST.equals(method) && (body.isObject() || body.isArray()),
                    "httpSpec.bodyTemplate");
            HttpTemplate.validateBody(body, inputSchema);
        }
        if (spec.summaryTemplate() != null) {
            HttpTemplate.validate(spec.summaryTemplate(), inputSchema);
        }
        return new Plan(method, target.compile(spec, inputSchema), body, HttpResponseProjection.from(spec),
                spec.summaryTemplate());
    }

    private static HttpMethod method(String name) {
        return switch (name) {
            case "GET" -> HttpMethod.GET;
            case "POST" -> HttpMethod.POST;
            default -> throw new AstraException(ErrorCode.E_FORBIDDEN, "声明式工具只接受 GET 或 POST");
        };
    }

    private Rendered render(Plan plan, ToolInvocation invocation) {
        JsonNode body = null;
        if (plan.body() != null && !plan.body().isNull()) {
            body = HttpTemplate.renderBody(plan.body(), invocation);
            if (body instanceof ObjectNode object && object.has(HrmsHttpTarget.IDENTITY_PARAM)) {
                object.put(HrmsHttpTarget.IDENTITY_PARAM, invocation.actor().rlzyId());
            }
        }
        return new Rendered(target.resolve(plan.route(), invocation), body);
    }

    private ToolResult execute(Plan plan, Rendered rendered, ToolInvocation invocation) {
        var request = client.method(plan.method()).uri(rendered.uri())
                .header(IDENTITY_HEADER, invocation.actor().rlzyId()).accept(MediaType.APPLICATION_JSON);
        if (invocation.effectId() != null) {
            request.header(IDEMPOTENCY_HEADER, invocation.effectId());
        }
        if (rendered.body() != null) {
            request.contentType(MediaType.APPLICATION_JSON).body(rendered.body());
        }
        try {
            var document = request.exchange((outgoing, response) -> {
                if (!response.getStatusCode().is2xxSuccessful()) {
                    throw new AstraException(ErrorCode.E_SEAM_MISSING, "HRMS HTTP 工具请求未成功",
                            Map.of("status", response.getStatusCode().value()));
                }
                byte[] bytes = response.getBody().readNBytes(MAX_RESPONSE_BYTES + 1);
                SpiChecks.require(bytes.length <= MAX_RESPONSE_BYTES, "httpResponse.size");
                return JSON.readTree(bytes);
            });
            SpiChecks.require(document != null && !document.isMissingNode(), "httpResponse.body");
            var masked = plan.projection().apply(document);
            return new ToolResult(masked.toString(), Trust.UNTRUSTED, null);
        } catch (RestClientException cause) {
            throw new AstraException(ErrorCode.E_SEAM_MISSING, "HRMS HTTP 工具响应不可用", Map.of(), cause);
        }
    }

    private record Rendered(URI uri, JsonNode body) {
    }

    private record Plan(HttpMethod method, HrmsHttpTarget.Route route, JsonNode body,
                        HttpResponseProjection projection, String summary) {
    }
}
