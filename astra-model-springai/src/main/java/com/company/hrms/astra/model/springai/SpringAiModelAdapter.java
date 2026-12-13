package com.company.hrms.astra.model.springai;

import com.company.hrms.astra.spi.model.ModelAdapter;
import com.company.hrms.astra.spi.model.ModelRequest;
import com.company.hrms.astra.spi.model.ModelResponse;
import org.springframework.ai.chat.metadata.EmptyUsage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.MessageAggregator;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** 将 Astra 的一次推理投影为 OpenAI 兼容请求，流式状态仅在单次调用内共享。 */
public final class SpringAiModelAdapter implements ModelAdapter {
    private static final Set<String> RESERVED_BODY_FIELDS = Set.of("model", "messages", "stream", "stream_options",
            "tools", "tool_choice", "functions", "function_call", "web_search_options", "n");

    private final OpenAiChatModel model;

    public SpringAiModelAdapter(OpenAiChatModel model) {
        this.model = schemaOnlyModel(Objects.requireNonNull(model));
    }

    @Override
    public ModelResponse respond(ModelRequest request, Consumer<String> onTextDelta) {
        Objects.requireNonNull(request);
        Objects.requireNonNull(onTextDelta);
        Prompt prompt = SpringAiChatPrompt.create(request);
        if (!request.streamingEnabled()) {
            // 降级请求直接返回 usage。仅在发送前剔除流式专用字段，避免网关拒绝同步请求。
            ((OpenAiChatOptions) prompt.getOptions()).setStreamOptions(null);
        }
        return SpringAiFailures.invoke(SpringAiFailures.CHAT, () -> request.streamingEnabled()
                ? stream(prompt, onTextDelta)
                : SpringAiChatResponse.convert(model.call(prompt)));
    }

    private ModelResponse stream(Prompt prompt, Consumer<String> onTextDelta) {
        var aggregate = new AtomicReference<ChatResponse>();
        var reportedUsage = new AtomicReference<Usage>();
        var frames = model.stream(prompt).doOnNext(frame -> {
            publishText(frame, onTextDelta);
            Usage usage = frame.getMetadata().getUsage();
            if (usage != null && !(usage instanceof EmptyUsage)) {
                reportedUsage.set(usage);
            }
        });

        // OpenAiChatModel 已合并协议片段，使用官方聚合器收集完整正文和工具提议。
        new MessageAggregator().aggregate(frames, aggregate::set).blockLast();
        return SpringAiChatResponse.convertStream(aggregate.get(), reportedUsage.get());
    }

    private static void publishText(ChatResponse frame, Consumer<String> onTextDelta) {
        var result = frame.getResult();
        if (result == null) {
            return;
        }
        String text = result.getOutput().getText();
        if (text != null && !text.isEmpty()) {
            onTextDelta.accept(text);
        }
    }

    private static OpenAiChatModel schemaOnlyModel(OpenAiChatModel supplied) {
        var savedOptions = supplied.getDefaultOptions();
        var defaults = savedOptions instanceof OpenAiChatOptions openAiOptions ? openAiOptions.copy()
                : OpenAiChatOptions.builder().internalToolExecutionEnabled(false).streamUsage(true).build();
        // Spring AI 会用模型默认工具填补空列表。清理副本，保证只有当前回合的 Schema 能被披露。
        // 是否发送 stream_options 由每次请求决定，不能从网关默认配置回填。
        defaults.setStreamOptions(null);
        defaults.setToolNames(Set.of());
        defaults.setToolCallbacks(List.of());
        defaults.setToolContext(Map.of());
        defaults.setTools(null);
        defaults.setToolChoice(null);
        defaults.setWebSearchOptions(null);
        if (defaults.getExtraBody() != null) {
            var extraBody = new HashMap<>(defaults.getExtraBody());
            extraBody.keySet().removeAll(RESERVED_BODY_FIELDS);
            defaults.setExtraBody(extraBody);
        }
        return supplied.mutate().defaultOptions(defaults)
                .toolExecutionEligibilityPredicate((options, response) -> false)
                .build();
    }
}
