package com.company.hrms.astra.hr.http;

import com.company.hrms.astra.hr.config.HttpHrmsProperties;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.spi.hrms.HrmsGateway;
import com.company.hrms.astra.spi.scope.DataScope;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/** 线程安全的自研 HRMS REST 适配器，写入故障与原键查单分属独立熔断通道。 */
public final class HttpHrmsGateway implements HrmsGateway {
    private static final String IDENTITY_HEADER = "X-Rlzy-Id";
    private static final String IDEMPOTENCY_HEADER = "Idempotency-Key";
    private static final int MAX_RESPONSE_BYTES = 1024 * 1024;
    private static final JsonMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private final RestClient client;
    private final HrmsHttpTarget target;
    private final HttpHrmsProperties.Paths routes;
    private final HttpHrmsProperties.Auth auth;
    private final CircuitBreaker reads;
    private final CircuitBreaker writes;
    private final CircuitBreaker receipts;

    public HttpHrmsGateway(RestClient client, HttpHrmsProperties properties) {
        this.client = client;
        target = new HrmsHttpTarget(properties.baseUrl(), properties.allowedHosts());
        routes = validatePaths(properties.paths());
        auth = properties.auth();
        var breaker = properties.circuitBreaker();
        var config = CircuitBreakerConfig.custom().slidingWindowSize(breaker.slidingWindowSize())
                .minimumNumberOfCalls(breaker.minimumNumberOfCalls()).failureRateThreshold(breaker.failureRateThreshold())
                .waitDurationInOpenState(breaker.openWait())
                .permittedNumberOfCallsInHalfOpenState(breaker.permittedCallsInHalfOpenState())
                .recordException(failure -> !(failure instanceof AstraException expected)
                        || expected.code() == ErrorCode.E_SEAM_MISSING).build();
        reads = CircuitBreaker.of("hrms-read", config);
        writes = CircuitBreaker.of("hrms-write", config);
        receipts = CircuitBreaker.of("hrms-receipt", config);
    }

    @Override
    public Optional<Identity> getIdentity(String rlzyId) {
        return call(reads, () -> Optional.ofNullable(get(routes.identity(), rlzyId, Map.of(), Response.OPTIONAL))
                .map(data -> decodeIdentity(data, rlzyId)));
    }

    @Override
    public Set<String> listSubordinateRlzyIds(String rlzyId) {
        return call(reads, () -> {
            var data = get(routes.subordinates(), rlzyId, Map.of(), Response.READ);
            if (!data.isArray()) {
                throw unavailable(null);
            }
            var ids = new LinkedHashSet<String>();
            data.forEach(id -> ids.add(requireText(id)));
            return Set.copyOf(ids);
        });
    }

    @Override
    public DataScope.DeptSet hrbpScope(String rlzyId) {
        return call(reads, () -> decode(get(routes.hrbpScope(), rlzyId, Map.of(), Response.READ), DataScope.DeptSet.class));
    }

    @Override
    public JsonNode read(ReadRequest request) {
        String targetRlzyId = request.targetRlzyId() == null ? request.rlzyId() : request.targetRlzyId();
        if (request.operation() == ReadOperation.MY_PROFILE && !request.rlzyId().equals(targetRlzyId)) {
            throw new AstraException(ErrorCode.E_DATA_SCOPE, "本人资料只允许本人查询");
        }
        return call(reads, () -> verifySubject(request.operation(), targetRlzyId,
                post(routes.read(), request.rlzyId(), request, null)));
    }

    @Override
    public WriteReceipt write(WriteRequest request) {
        return call(writes, () -> decodeReceipt(post(routes.write(), request.rlzyId(), request, request.effectId())));
    }

    @Override
    public Optional<WriteReceipt> findReceiptByIdempotencyKey(ReceiptLookup lookup) {
        return call(receipts, () -> Optional.ofNullable(get(routes.receipts(), lookup.rlzyId(),
                Map.of("operation", lookup.operation().name(), "effectId", lookup.effectId()), Response.OPTIONAL))
                .map(HttpHrmsGateway::decodeReceipt));
    }

    private JsonNode get(String path, String rlzyId, Map<String, String> query, Response kind) {
        var spec = client.get().uri(target.resolve(path, withIdentity(rlzyId, query)));
        return headers(spec, rlzyId).exchange((request, reply) -> receive(reply, kind));
    }

    private JsonNode post(String path, String rlzyId, Object body, String effectId) {
        var spec = client.post().uri(target.resolve(path, withIdentity(rlzyId, Map.of())))
                .contentType(MediaType.APPLICATION_JSON);
        headers(spec, rlzyId);
        if (effectId != null) {
            spec.header(IDEMPOTENCY_HEADER, headerValue(effectId));
        }
        // RestClient 的 DEBUG 信息只能看到字节数组类型，不包含请求中的人员资料或薪酬。
        return spec.body(encode(body)).exchange((request, reply) -> receive(reply,
                effectId == null ? Response.READ : Response.WRITE));
    }

    private RestClient.RequestHeadersSpec<?> headers(RestClient.RequestHeadersSpec<?> spec, String rlzyId) {
        spec.accept(MediaType.APPLICATION_JSON).header(IDENTITY_HEADER, headerValue(rlzyId));
        if (auth.token() != null && !auth.token().isEmpty()) {
            spec.headers(headers -> {
                if ("Authorization".equalsIgnoreCase(auth.header())) {
                    headers.setBearerAuth(auth.token());
                } else {
                    headers.set(auth.header(), auth.token());
                }
            });
        }
        return spec;
    }

    private static JsonNode receive(ClientHttpResponse reply, Response kind) throws IOException {
        var status = reply.getStatusCode();
        if (kind == Response.OPTIONAL && (status.value() == 404 || status.value() == 204)) {
            return null;
        }
        if (status.is2xxSuccessful()) {
            return readBody(reply);
        }
        if (status.is4xxClientError() && status.value() != 408 && status.value() != 429) {
            throw rejected(reply, status, kind);
        }
        throw unavailable(null);
    }

    private static AstraException rejected(ClientHttpResponse reply, HttpStatusCode status, Response kind) throws IOException {
        if (kind != Response.WRITE) {
            var code = status.value() == 403 || status.value() == 401 ? ErrorCode.E_FORBIDDEN : ErrorCode.E_RELATION;
            return new AstraException(code, "HRMS 拒绝读取请求");
        }
        var failure = readBody(reply);
        if (!failure.isObject() || !"none".equals(failure.path("effect").textValue())) {
            return unavailable(null);
        }
        // 反向代理的通用错误和未约定的业务码不能证明原幂等键未落单。
        return switch (failure.path("code").asText()) {
            case "E_FORBIDDEN" -> HrmsGateway.rejectedWrite(ErrorCode.E_FORBIDDEN);
            case "E_DATA_SCOPE" -> HrmsGateway.rejectedWrite(ErrorCode.E_DATA_SCOPE);
            case "E_RELATION" -> HrmsGateway.rejectedWrite(ErrorCode.E_RELATION);
            default -> unavailable(null);
        };
    }

    private static JsonNode readBody(ClientHttpResponse reply) throws IOException {
        byte[] bytes = reply.getBody().readNBytes(MAX_RESPONSE_BYTES + 1);
        if (bytes.length == 0 || bytes.length > MAX_RESPONSE_BYTES) {
            throw unavailable(null);
        }
        var data = JSON.readTree(bytes);
        if (data == null || data.isMissingNode()) {
            throw unavailable(null);
        }
        return data;
    }

    private static Identity decodeIdentity(JsonNode data, String requested) {
        return decode(requireSubject(data, requested), Identity.class);
    }

    private static JsonNode verifySubject(ReadOperation operation, String requested, JsonNode data) {
        return switch (operation) {
            case MY_PROFILE, EMPLOYEE_PROFILE -> requireSubject(data, requested);
            case PAYSLIP -> data.isNull() ? data : requireSubject(data, requested);
            default -> data;
        };
    }

    private static JsonNode requireSubject(JsonNode data, String requested) {
        // 即使上游错配结果，也不能让他人的工资条进入当前会话的可解密明细。
        if (!requested.equals(data.path(HrmsHttpTarget.IDENTITY_PARAM).textValue())) {
            throw unavailable(null);
        }
        return data;
    }

    private static WriteReceipt decodeReceipt(JsonNode data) {
        return new WriteReceipt(requireText(data.path("receiptId")), requireText(data.path("status")));
    }

    private static <T> T decode(JsonNode data, Class<T> type) {
        if (!data.isObject()) {
            throw unavailable(null);
        }
        try {
            return JSON.treeToValue(data, type);
        } catch (JsonProcessingException failure) {
            throw unavailable(failure);
        }
    }

    private static byte[] encode(Object body) {
        try {
            return JSON.writeValueAsBytes(body);
        } catch (JsonProcessingException failure) {
            throw unavailable(failure);
        }
    }

    private static <T> T call(CircuitBreaker breaker, Supplier<T> action) {
        try {
            return breaker.executeSupplier(action);
        } catch (RestClientException | CallNotPermittedException failure) {
            throw unavailable(failure);
        }
    }

    private static AstraException unavailable(Throwable cause) {
        return new AstraException(ErrorCode.E_SEAM_MISSING, "HRMS 响应不可确认", Map.of(), cause);
    }

    private static String requireText(JsonNode value) {
        if (!SpiChecks.hasText(value.textValue())) {
            throw unavailable(null);
        }
        return value.textValue();
    }

    private static String headerValue(String value) {
        SpiChecks.require(SpiChecks.hasText(value) && value.chars().noneMatch(Character::isISOControl), "hrms.header");
        return value;
    }

    private static Map<String, String> withIdentity(String rlzyId, Map<String, String> query) {
        var params = new LinkedHashMap<>(query);
        params.put(HrmsHttpTarget.IDENTITY_PARAM, rlzyId);
        return params;
    }

    private static HttpHrmsProperties.Paths validatePaths(HttpHrmsProperties.Paths paths) {
        HrmsHttpTarget.configuredPath(paths.identity(), "hrms.paths.identity");
        HrmsHttpTarget.configuredPath(paths.subordinates(), "hrms.paths.subordinates");
        HrmsHttpTarget.configuredPath(paths.hrbpScope(), "hrms.paths.hrbpScope");
        HrmsHttpTarget.configuredPath(paths.receipts(), "hrms.paths.receipts");
        HrmsHttpTarget.configuredPath(paths.read(), "hrms.paths.read");
        HrmsHttpTarget.configuredPath(paths.write(), "hrms.paths.write");
        return paths;
    }

    private enum Response { READ, OPTIONAL, WRITE }
}
