package com.company.hrms.astra.ledger;

import com.company.hrms.astra.protocol.Event;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.core.JsonProcessingException;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.company.hrms.astra.ledger.LedgerFields.TOOL_NAME;
import static com.company.hrms.astra.ledger.LedgerFields.TOOL_USE_ID;
import static com.company.hrms.astra.protocol.EventTypes.*;

/** 从已验证账本纯函数投影会话时间轴，不读取或解密任何敏感明细。 */
public final class TimelineProjector {

    private static final JsonMapper JSON = new JsonMapper();
    private static final String TODO = "todo_write";
    private static final String PRESENT = "file_present";
    private static final String VIEW = "ui_render";

    private TimelineProjector() {
    }

    public static Timeline project(LedgerSnapshot snapshot) {
        String sessionKey = snapshot.state().sessionKey();
        var verified = LedgerSnapshot.restore(sessionKey, snapshot.head(), snapshot.events(), snapshot.state().registers());
        var entries = new ArrayList<Timeline.Entry>();
        var revisions = new ArrayList<Timeline.RevisionChange>();
        var toolNames = new HashMap<String, String>();
        var timing = new TurnTiming();
        for (StoredEvent row : verified.events()) {
            var event = row.event();
            var position = new Timeline.Position(event.seq(), event.at());
            if (TURN_REVISION_PIN.equals(event.type()) && event.data().path("fromRevision").isIntegralNumber()) {
                int from = event.data().path("fromRevision").intValue();
                int to = event.data().path("toRevision").intValue();
                if (from > 0 && to > 0 && from != to) {
                    revisions.add(new Timeline.RevisionChange(position, from, to));
                }
            }
            if (row.hasEncryptedDetails()) {
                // 加密行的通用载荷不参与正文投影，只保留进度和可解锁占位。
                if (TOOL_RESULT.equals(event.type())) {
                    entries.add(progress(position, event.data(), toolNames, Timeline.ToolStatus.COMPLETED, null));
                }
                entries.add(new Timeline.SecureCard(position));
                continue;
            }
            timing.observe(event);
            addVisible(verified.state(), entries, new RowView(position, event, timing), toolNames);
        }
        return new Timeline(sessionKey, entries, verified.head().seq(), runState(verified.state()), revisions);
    }

    private static Timeline.RunState runState(LedgerState state) {
        if (state.openTurn() != null) {
            return Timeline.RunState.RUNNING;
        }
        return state.parkedTurn() == null ? Timeline.RunState.IDLE : Timeline.RunState.PARKED;
    }

    private static void addVisible(LedgerState state, List<Timeline.Entry> entries, RowView row,
                                   Map<String, String> toolNames) {
        var event = row.event();
        var position = row.position();
        var data = event.data();
        switch (event.type()) {
            case TURN_START -> {
                if (data.path("modelFallback").booleanValue()) {
                    entries.add(new Timeline.ModelNotice(position, "所选模型档位 " + data.path("requestedModelProvider").asText()
                            + " 已停用，本回合已切换至默认档位 " + data.path("modelProvider").asText()
                            + "（" + data.path("model").asText() + "）"));
                }
            }
            case INBOX -> {
                if (data.path("rejected").booleanValue()) {
                    entries.add(new Timeline.ModelNotice(position, "模型档位不可用，本条消息未执行，请重新选择模型后发送"));
                }
            }
            case USER_MESSAGE, ASSISTANT_MESSAGE -> {
                Timeline.Role role = USER_MESSAGE.equals(event.type()) ? Timeline.Role.USER : Timeline.Role.ASSISTANT;
                if (data.path("text").isTextual()) {
                    boolean assistant = role == Timeline.Role.ASSISTANT;
                    entries.add(new Timeline.Message(position, role, data.path("text").textValue(),
                            assistant ? row.timing().model : null, assistant ? row.timing().elapsed(event.at()) : null));
                }
            }
            case TOOL_CALL -> {
                toolNames.put(data.path(TOOL_USE_ID).textValue(), data.path(TOOL_NAME).textValue());
                entries.add(progress(position, data, toolNames, Timeline.ToolStatus.STARTED, null));
            }
            case TOOL_RESULT -> {
                var progress = progress(position, data, toolNames, Timeline.ToolStatus.COMPLETED,
                        data.path("summaryText").textValue());
                entries.add(progress);
                var card = card(position, data, progress.toolName());
                if (card instanceof Timeline.TodoPlan) {
                    entries.removeIf(Timeline.TodoPlan.class::isInstance);
                }
                if (card != null) {
                    entries.add(card);
                }
            }
            case DECISION_STATE -> {
                if (data.path("revision").intValue() == 1) {
                    var decision = state.decisions().get(event.registerKey());
                    if (decision.request().kind() == DecisionSnapshot.Kind.USER_QUESTION) {
                        entries.add(new Timeline.QuestionCard(position, event.registerKey(), decision.status(),
                                decision.revision(), decision.request().argsPreview().path("questions"),
                                decision.answer() == null ? null : decision.answer().response()));
                        return;
                    }
                    entries.add(new Timeline.ApprovalCard(position, decision.request().decisionId(),
                            decision.request().toolName(), decision.request().summary(), decision.status(),
                            decision.revision()));
                }
            }
            default -> { }
        }
    }

    /** 推理使用已经过账本验证的会话，逆序查找，避免每步重新构造整条时间轴。 */
    public static List<Timeline.Todo> latestTodos(LedgerSnapshot snapshot) {
        var rows = snapshot.events();
        for (int index = rows.size() - 1; index >= 0; index--) {
            var row = rows.get(index);
            var event = row.event();
            if (!row.hasEncryptedDetails() && TOOL_RESULT.equals(event.type())
                    && TODO.equals(event.data().path(TOOL_NAME).asText())) {
                var position = new Timeline.Position(event.seq(), event.at());
                if (card(position, event.data(), TODO) instanceof Timeline.TodoPlan plan) {
                    return plan.todos();
                }
            }
        }
        return List.of();
    }

    private static Timeline.Entry card(Timeline.Position position, JsonNode data, String name) {
        if (data.has("errorCode") || data.path("skipped").asBoolean()
                || !(TODO.equals(name) || PRESENT.equals(name) || VIEW.equals(name))) {
            return null;
        }
        var summary = data.path("summaryText").asText();
        String open = "<untrusted_tool_data tool=\"" + name + "\">\n";
        int end = summary.indexOf("\n</untrusted_tool_data>");
        if (summary.startsWith(open) && end >= open.length()) {
            summary = summary.substring(open.length(), end).replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
        }
        try {
            var body = JSON.readTree(summary);
            if (TODO.equals(name) && body.path("todos").isArray()) {
                var todos = new ArrayList<Timeline.Todo>();
                for (var item : body.path("todos")) {
                    todos.add(JSON.treeToValue(item, Timeline.Todo.class));
                }
                return new Timeline.TodoPlan(position, todos);
            }
            if (PRESENT.equals(name) && "deliverable".equals(body.path("kind").asText())) {
                return new Timeline.FileArtifact(position, body.path("path").asText(), body.path("fileName").asText(),
                        body.path("title").asText(), body.path("description").asText(), body.path("sizeBytes").asLong(),
                        body.path("mimeType").asText(), body.path("sha256").asText());
            }
            if (VIEW.equals(name) && body.path("spec").isObject()) {
                return new Timeline.UiView(position, body.path("viewType").asText(), body.path("title").asText(),
                        body.path("subtitle").textValue(), body.get("spec"));
            }
            return null;
        } catch (JsonProcessingException truncated) {
            // 截断或旧格式的摘要只能展示为工具进度。
            return null;
        }
    }

    private static Timeline.ToolProgress progress(Timeline.Position position, JsonNode data,
                                                   Map<String, String> toolNames, Timeline.ToolStatus status,
                                                   String summary) {
        String id = data.path(TOOL_USE_ID).textValue();
        String name = data.path(TOOL_NAME).textValue();
        String toolName = name == null ? toolNames.get(id) : name;
        return new Timeline.ToolProgress(position, id, toolName, status, summary, PolicyCitations.project(toolName, summary));
    }

    // 每次投影独享。挂起与恢复沿用同一回合号，只累计实际执行区间，不计人工等待。
    private static final class TurnTiming {
        private int turn;
        private Instant start;
        private long previousMs;
        private String model;

        void observe(Event event) {
            switch (event.type()) {
                case TURN_START -> {
                    var data = event.data();
                    int number = data.path("turn").asInt();
                    if (number != turn) {
                        previousMs = 0;
                        turn = number;
                    }
                    model = data.path("model").textValue();
                    start = event.at();
                }
                case REQUEST_HEADER -> model = event.data().path("model").asText(model);
                case TURN_END -> {
                    if (start != null) {
                        previousMs = elapsed(event.at());
                        start = null;
                    }
                }
                default -> { }
            }
        }

        Long elapsed(Instant at) {
            return start == null ? null : previousMs + Math.max(0, Duration.between(start, at).toMillis());
        }
    }

    private record RowView(Timeline.Position position, Event event, TurnTiming timing) {
    }
}
