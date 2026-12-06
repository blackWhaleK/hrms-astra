package com.company.hrms.astra.core;

import com.company.hrms.astra.ledger.LedgerSnapshot;
import com.company.hrms.astra.spi.model.ModelMessage;
import com.company.hrms.astra.spi.model.ModelToolCall;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;

import static com.company.hrms.astra.protocol.EventTypes.*;

final class ModelHistory {
    private ModelHistory() {
    }

    static List<ModelMessage> read(LedgerSnapshot snapshot) {
        var messages = new ArrayList<ModelMessage>();
        for (var row : snapshot.events()) {
            var event = row.event();
            var data = event.data();
            switch (event.type()) {
                case USER_MESSAGE -> messages.add(new ModelMessage.User(data.path("text").asText()));
                case ASSISTANT_MESSAGE -> assistant(messages, data);
                case TOOL_RESULT -> messages.add(new ModelMessage.Tool(data.path("toolUseId").asText(),
                        data.path("toolName").asText(), data.path("summaryText").asText()));
                case COMPACTION_SUMMARY -> {
                    messages.clear();
                    messages.add(new ModelMessage.User("先前对话摘要：" + data.path("summaryText").asText()));
                }
                default -> { }
            }
        }
        return List.copyOf(messages);
    }

    static ModelToolCall pendingCall(LedgerSnapshot snapshot, String id) {
        for (int index = snapshot.events().size() - 1; index >= 0; index--) {
            var event = snapshot.events().get(index).event();
            if (TOOL_CALL.equals(event.type()) && id.equals(event.data().path("toolUseId").asText())) {
                return call(event.data());
            }
        }
        throw new IllegalStateException("账本缺少待执行工具调用");
    }

    private static void assistant(List<ModelMessage> messages, JsonNode data) {
        if (data.has("correction")) {
            messages.add(new ModelMessage.User("运行时格式纠偏：" + data.path("correction").asText()
                    + "。请使用结构化工具调用或给出简洁完整的回答。"));
            return;
        }
        var calls = new ArrayList<ModelToolCall>();
        data.path("toolCalls").forEach(value -> calls.add(call(value)));
        messages.add(new ModelMessage.Assistant(data.path("text").asText(), calls));
    }

    private static ModelToolCall call(JsonNode data) {
        return new ModelToolCall(data.path("toolUseId").asText(), data.path("toolName").asText(),
                data.path("rawArguments").asText());
    }
}
