package com.company.hrms.astra.ledger;

import com.company.hrms.astra.protocol.Event;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.company.hrms.astra.ledger.LedgerFields.TOOL_NAME;
import static com.company.hrms.astra.ledger.LedgerFields.TOOL_USE_ID;
import static com.company.hrms.astra.protocol.EventTypes.*;

/** 从已验证账本纯函数投影会话时间轴，不读取或解密任何敏感明细。 */
public final class TimelineProjector {

    private TimelineProjector() {
    }

    public static Timeline project(LedgerSnapshot snapshot) {
        String sessionKey = snapshot.state().sessionKey();
        var verified = LedgerSnapshot.restore(sessionKey, snapshot.head(), snapshot.events(), snapshot.state().registers());
        var entries = new ArrayList<Timeline.Entry>();
        var revisions = new ArrayList<Timeline.RevisionChange>();
        var toolNames = new HashMap<String, String>();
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
            addVisible(verified.state(), entries, new RowView(position, event), toolNames);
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
                    entries.add(new Timeline.Message(position, role, data.path("text").textValue()));
                }
            }
            case TOOL_CALL -> {
                toolNames.put(data.path(TOOL_USE_ID).textValue(), data.path(TOOL_NAME).textValue());
                entries.add(progress(position, data, toolNames, Timeline.ToolStatus.STARTED, null));
            }
            case TOOL_RESULT -> entries.add(progress(position, data, toolNames, Timeline.ToolStatus.COMPLETED,
                    data.path("summaryText").textValue()));
            case DECISION_STATE -> {
                if (data.path("revision").intValue() == 1) {
                    var decision = state.decisions().get(event.registerKey());
                    entries.add(new Timeline.ApprovalCard(position, decision.request().decisionId(),
                            decision.request().toolName(), decision.request().summary(), decision.status(),
                            decision.revision()));
                }
            }
            default -> { }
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

    private record RowView(Timeline.Position position, Event event) {
    }
}
