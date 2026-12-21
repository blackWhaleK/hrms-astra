package com.company.hrms.astra.recruit.gateway;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.recruit.config.RecruitProperties;
import com.company.hrms.astra.recruit.model.ResumeSummary;
import com.company.hrms.astra.spi.SpiChecks;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.timelimiter.TimeLimiter;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.util.Timeout;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.scheduling.concurrent.CustomizableThreadFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** 独立连接池、限时器和熔断器的线程安全招聘适配器，随 Spring 上下文关闭。 */
public final class HttpRecruitGateway implements RecruitGateway, AutoCloseable {
    private static final int MAX_RESPONSE_BYTES = 1024 * 1024;
    private static final int MAX_CONCURRENCY = 8;
    private static final int BREAKER_WINDOW = 10;
    private static final int MIN_CALLS = 5;
    private static final JsonMapper JSON = JsonMapper.builder().addModule(new JavaTimeModule())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private final URI endpoint;
    private final CloseableHttpClient transport;
    private final RestClient client;
    private final TimeLimiter limit;
    private final CircuitBreaker breaker = CircuitBreaker.of("recruit-read", CircuitBreakerConfig.custom()
            .slidingWindowSize(BREAKER_WINDOW).minimumNumberOfCalls(MIN_CALLS).build());
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(0, MAX_CONCURRENCY, 1, TimeUnit.MINUTES,
            new SynchronousQueue<>(), new CustomizableThreadFactory("recruit-read-"));

    public HttpRecruitGateway(RecruitProperties settings) {
        endpoint = settings.recentEndpoint();
        var timeout = Timeout.ofMilliseconds(settings.timeoutMs());
        limit = TimeLimiter.of(Duration.ofMillis(settings.timeoutMs()));
        var connection = ConnectionConfig.custom().setConnectTimeout(timeout).setSocketTimeout(timeout).build();
        var pool = PoolingHttpClientConnectionManagerBuilder.create().setDefaultConnectionConfig(connection)
                .setMaxConnPerRoute(MAX_CONCURRENCY).setMaxConnTotal(MAX_CONCURRENCY).build();
        // 认证头只允许发给已核验的固定目标，重定向和重试都不能绕过这次校验。
        transport = HttpClients.custom().setConnectionManager(pool).disableRedirectHandling()
                .disableAutomaticRetries().disableCookieManagement().build();
        var factory = new HttpComponentsClientHttpRequestFactory(transport);
        factory.setConnectionRequestTimeout(settings.timeoutMs());
        factory.setReadTimeout(settings.timeoutMs());
        var builder = RestClient.builder().requestFactory(factory);
        if (!settings.serviceToken().isBlank()) {
            builder.defaultHeaders(headers -> headers.setBearerAuth(settings.serviceToken()));
        }
        client = builder.build();
    }

    @Override
    public List<ResumeSummary> recentResumes(String rlzyId, String keyword) {
        SpiChecks.text(rlzyId, "rlzy_id");
        SpiChecks.require(rlzyId.chars().noneMatch(Character::isISOControl), "rlzy_id");
        try {
            // 总时限覆盖响应体读取，防止持续滴流绕过套接字超时。超时计入本通道熔断。
            return breaker.executeCallable(() -> limit.executeFutureSupplier(
                    () -> workers.submit(() -> request(rlzyId, keyword))));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable(interrupted);
        } catch (AstraException failure) {
            throw failure;
        } catch (Exception failure) {
            throw unavailable(failure);
        }
    }

    private List<ResumeSummary> request(String rlzyId, String keyword) throws IOException {
        URI target = UriComponentsBuilder.fromUri(endpoint).queryParam("rlzy_id", "{id}")
                .encode().buildAndExpand(rlzyId).toUri();
        var body = JSON.createObjectNode().put("rlzy_id", rlzyId);
        if (keyword != null && !keyword.isEmpty()) {
            body.put("keyword", keyword);
        }
        // 用字节传输并自行处理状态，避免默认错误异常携带上游响应正文。
        return client.post().uri(target).header("X-Rlzy-Id", rlzyId).contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON).body(JSON.writeValueAsBytes(body))
                .exchange((request, response) -> readResumes(response));
    }

    private static List<ResumeSummary> readResumes(ClientHttpResponse response) throws IOException {
        if (!response.getStatusCode().is2xxSuccessful()) {
            throw unavailable(null);
        }
        var bytes = response.getBody().readNBytes(MAX_RESPONSE_BYTES + 1);
        if (bytes.length == 0 || bytes.length > MAX_RESPONSE_BYTES) {
            throw unavailable(null);
        }
        return List.of(JSON.readValue(bytes, ResumeSummary[].class));
    }

    private static AstraException unavailable(Exception cause) {
        return new AstraException(ErrorCode.E_SEAM_MISSING, "招聘系统暂不可用", Map.of(), cause);
    }

    @Override
    public void close() throws IOException {
        workers.shutdownNow();
        transport.close();
    }
}
