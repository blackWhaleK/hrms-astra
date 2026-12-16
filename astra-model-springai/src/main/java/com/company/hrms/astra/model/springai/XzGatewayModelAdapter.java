package com.company.hrms.astra.model.springai;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.spi.model.ModelAdapter;
import com.company.hrms.astra.spi.model.ModelRequest;
import com.company.hrms.astra.spi.model.ModelResponse;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** 公司内文本生成客户端。实例可跨会话复用，流水、身份、工具分片和诊断均限定在单次请求内。 */
public final class XzGatewayModelAdapter implements ModelAdapter {
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyyMMdd", Locale.ROOT);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.ROOT);
    private static final ScheduledThreadPoolExecutor DEADLINES = deadlines();
    private final XzGatewayOptions options;
    private final Clock clock;
    private final URI endpoint;
    private final HttpClient client;

    public XzGatewayModelAdapter(XzGatewayOptions options) {
        this(options, Clock.systemUTC());
    }

    XzGatewayModelAdapter(XzGatewayOptions options, Clock clock) {
        this.options = options;
        this.clock = clock;
        endpoint = URI.create(options.baseUrl().replaceFirst("/+$", "") + options.chatPath());
        var builder = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(options.timeoutMs()));
        if (options.sslSkipVerify()) {
            XzGatewayTls.configure(builder);
        }
        client = builder.build();
    }

    @Override
    public ModelResponse respond(ModelRequest request, Consumer<String> onTextDelta) {
        SpiChecks.text(request.rlzyId(), "rlzyId");
        String seq = sequence();
        var diagnostic = new LinkedHashMap<String, Object>();
        diagnostic.put("reqSeqNo", seq);
        var http = request(request, seq);
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(options.timeoutMs());
        try {
            var response = client.send(http, HttpResponse.BodyHandlers.ofInputStream());
            try (var stream = response.body()) {
                // ofInputStream 在收到响应头时就返回，另行限制 SSE/同步响应体读取，防止半帧长期占用租约。
                var timeout = DEADLINES.schedule(() -> {
                    stream.close();
                    return null;
                }, deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
                try {
                    var reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
                    var decoder = new XzChatResponse(diagnostic, options.accessCode(), onTextDelta);
                    return decoder.read(response, reader, request.streamingEnabled());
                } finally {
                    timeout.cancel(false);
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AstraException(ErrorCode.E_SEAM_MISSING, "公司内网关调用中断", diagnostic, interrupted);
        } catch (IOException cause) {
            throw new AstraException(ErrorCode.E_SEAM_MISSING, "公司内网关通信失败", diagnostic, cause);
        }
    }

    private HttpRequest request(ModelRequest request, String seq) {
        var h = options.headers();
        var now = clock.instant().atZone(SHANGHAI);
        var builder = HttpRequest.newBuilder(endpoint).timeout(Duration.ofMillis(options.timeoutMs()))
                .header("Content-Type", "application/json")
                .header("Accept", request.streamingEnabled() ? "text/event-stream" : "application/json")
                .header("reqSysId", h.reqSysId()).header("sourSysId", h.sourSysId())
                .header("servId", h.servId()).header("subServId", h.subServId())
                .header("reqDate", DATE.format(now)).header("reqTime", TIME.format(now))
                .header("reqSeqNo", seq).header("globSeqNo", sequence())
                .header("bizScenario", h.bizScenario()).header("userIdType", h.userIdType())
                .header("userId", request.rlzyId()).header("Authorization", "Bearer " + options.accessCode())
                .header("enableThinking", Boolean.toString(h.enableThinking()));
        if (SpiChecks.hasText(h.branchId())) {
            builder.header("branchId", h.branchId());
        }
        if (SpiChecks.hasText(h.info())) {
            builder.header("info", h.info());
        }
        return builder.POST(HttpRequest.BodyPublishers.ofString(XzChatBody.encode(request, options))).build();
    }

    private static String sequence() {
        // 不依赖 Pod 本地计数器和时钟精度，跨副本使用独立的 122 位随机流水。
        return UUID.randomUUID().toString().replace("-", "");
    }

    private static ScheduledThreadPoolExecutor deadlines() {
        var executor = new ScheduledThreadPoolExecutor(1, task -> {
            var thread = new Thread(task, "astra-xz-timeout");
            thread.setDaemon(true);
            return thread;
        });
        executor.setRemoveOnCancelPolicy(true);
        return executor;
    }
}
