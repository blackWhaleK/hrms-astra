package com.company.hrms.astra.model.springai;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.spi.model.ModelMessage;
import com.company.hrms.astra.spi.model.ModelResponse;
import com.company.hrms.astra.spi.model.ModelResponse.FinishReason;
import com.company.hrms.astra.spi.model.ModelToolCall;
import com.fasterxml.jackson.core.ErrorReportConfiguration;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** 单次推理的响应累积器。同步报文和 SSE 共享错误检查、工具聚合及终止语义。 */
final class XzChatResponse {
    // 解析异常保留 cause，但不回显错误词元或原始响应，避免代理返回的凭据被带进异常链。
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
            .errorReportConfiguration(ErrorReportConfiguration.builder().maxErrorTokenLength(0)
                    .maxRawContentLength(0).build()).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9_.-]{1,128}");
    private static final String BLOCKED = "抱歉，这个问题暂时无法回答，请换个问题试试。";
    private final Map<String, Object> diagnostic;
    private final String secret;
    private final Consumer<String> deltas;
    private final StringBuilder text = new StringBuilder();
    private final Map<Integer, Call> calls = new TreeMap<>();
    private ModelResponse.Usage usage;
    private String finish = "";
    private boolean blocked;

    XzChatResponse(Map<String, Object> diagnostic, String secret, Consumer<String> deltas) {
        this.diagnostic = diagnostic;
        this.secret = secret;
        this.deltas = deltas;
    }

    ModelResponse read(HttpResponse<?> response, BufferedReader input, boolean streaming) throws IOException {
        diagnostic.put("httpStatus", response.statusCode());
        var headers = response.headers();
        headers.firstValue("rspSeqNo").ifPresent(value -> remember("rspSeqNo", value));
        var code = headers.firstValue("rspCode");
        code.ifPresent(value -> remember("rspCode", value));
        boolean failed = response.statusCode() / 100 != 2 || code.filter(value -> !"0000".equals(value)).isPresent();
        String first = firstLine(input);
        // 请求流式时，代理仍可能返回同步 JSON 错误，不能当成空流忽略。
        if (!streaming || first.stripLeading().startsWith("{")) {
            var body = new StringBuilder(first);
            for (String line; (line = input.readLine()) != null;) {
                body.append('\n').append(line);
            }
            accept(body.toString(), false, failed);
        } else {
            readEvents(first, input, failed);
        }
        if (failed || (!blocked && finish.isBlank())) {
            throw failure();
        }
        return result(streaming);
    }

    private static String firstLine(BufferedReader input) throws IOException {
        String line;
        do {
            line = input.readLine();
        } while (line != null && line.isBlank());
        return line == null ? "" : line;
    }

    private void readEvents(String first, BufferedReader input, boolean failed) throws IOException {
        var data = new StringBuilder();
        for (String line = first; line != null; line = input.readLine()) {
            if (line.startsWith("data:")) {
                data.append(line.substring("data:".length()).stripLeading()).append('\n');
            } else if (line.isEmpty() && !data.isEmpty()) {
                if ("[DONE]".equals(data.toString().strip())) {
                    return;
                }
                accept(data.toString(), true, failed);
                data.setLength(0);
            }
        }
        if (!data.isEmpty() && !"[DONE]".equals(data.toString().strip())) {
            accept(data.toString(), true, failed);
        }
    }

    private void accept(String body, boolean stream, boolean failed) throws IOException {
        var frame = JSON.readTree(body);
        if (frame.hasNonNull("error") || frame.hasNonNull("code") || failed) {
            remember("gatewayCode", frame.path("error").path("code").asText(frame.path("code").asText()));
            throw failure();
        }
        var tokens = frame.path("usage");
        if (tokens.hasNonNull("prompt_tokens") && tokens.hasNonNull("completion_tokens")) {
            usage = new ModelResponse.Usage(count(tokens.path("prompt_tokens")), count(tokens.path("completion_tokens")));
        }
        var choice = frame.path("choices").path(0);
        if (choice.isMissingNode()) {
            return;
        }
        finish = choice.path("finish_reason").asText(finish);
        blocked |= choice.path("flag").asInt() == 1 || "safe".equals(finish);
        var message = choice.path(stream ? "delta" : "message");
        String content = message.path("content").asText("");
        text.append(content);
        if (stream && !content.isEmpty()) {
            deltas.accept(content);
        }
        if (!blocked) {
            collectCalls(message);
        }
    }

    private long count(JsonNode value) {
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() < 0) {
            throw failure();
        }
        return value.longValue();
    }

    private void collectCalls(JsonNode message) {
        int position = 0;
        for (var part : message.path("tool_calls")) {
            int index = part.path("index").asInt(position++);
            var call = calls.computeIfAbsent(index, ignored -> new Call());
            call.id.append(part.path("id").asText(""));
            call.append(part.path("function"));
        }
        if (position == 0 && message.hasNonNull("function_call")) {
            calls.computeIfAbsent(0, ignored -> new Call()).append(message.path("function_call"));
        }
    }

    private ModelResponse result(boolean streaming) {
        // 安全算子可能在最后一帧才拦截。此时绝不能把前面已收集的调用交给工具门卫。
        if (blocked) {
            // 流式中途拦截时已推送的正文无法撤回，保留正文使最终消息和增量一致，仅空正文补提示。
            // 公司内联调需确认网关是否会先下发部分正文、再返回 safe 或 flag=1，以及是否自带替换文案。
            if (text.toString().isBlank()) {
                text.setLength(0);
                text.append(BLOCKED);
                if (streaming) {
                    deltas.accept(BLOCKED);
                }
            }
            return new ModelResponse(new ModelMessage.Assistant(text.toString(), List.of()), FinishReason.STOP, usage);
        }
        var reason = switch (finish) {
            case "stop", "normal" -> FinishReason.STOP;
            case "tool_calls", "function_call" -> FinishReason.TOOL_CALLS;
            case "length" -> FinishReason.LENGTH;
            case "content_filter" -> FinishReason.OTHER;
            default -> throw failure();
        };
        var proposals = new ArrayList<ModelToolCall>();
        if (reason == FinishReason.TOOL_CALLS && calls.isEmpty()) {
            throw failure();
        }
        if (reason == FinishReason.TOOL_CALLS || reason == FinishReason.STOP) {
            for (var call : calls.values()) {
                if (call.name.isEmpty()) {
                    throw failure();
                }
                String id = call.id.isEmpty() ? "call_" + UUID.randomUUID() : call.id.toString();
                proposals.add(new ModelToolCall(id, call.name.toString(), call.arguments.toString()));
            }
        }
        return new ModelResponse(new ModelMessage.Assistant(text.toString(), proposals), reason, usage);
    }

    private void remember(String key, String value) {
        // 不采集 message 或原始报文，错误码和响应流水也视为不可信输入。
        if (IDENTIFIER.matcher(value).matches() && !value.contains(secret) && !value.equalsIgnoreCase("Authorization")) {
            diagnostic.put(key, value);
        }
    }

    private AstraException failure() {
        return new AstraException(ErrorCode.E_SEAM_MISSING, "公司内网关响应失败或不完整", diagnostic);
    }

    private static final class Call {
        private final StringBuilder id = new StringBuilder();
        private final StringBuilder name = new StringBuilder();
        private final StringBuilder arguments = new StringBuilder();

        void append(JsonNode function) {
            name.append(function.path("name").asText(""));
            arguments.append(function.path("arguments").asText(""));
        }
    }
}
