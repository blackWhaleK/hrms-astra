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
        var toolNames = new HashMap<String, String>();
        for (StoredEvent row : verified.events()) {
            var event = row.event();
            var position = new Timeline.Position(event.seq(), event.at());
            if (row.hasEncryptedDetails()) {
                // 加密行的通用载荷不参与正文投影，只保留进度和可解锁占位。
                if (TOOL_RESULT.equals(event.type())) {
                    entries.add(progress(position, event.data(), toolNames, Timeline.ToolStatus.COMPLETED));
                }
                entries.add(new Timeline.SecureCard(position));
                continue;
            }
            addVisible(verified.state(), entries, new RowView(position, event), toolNames);
        }
        return new Timeline(sessionKey, entries);
    }

    private static void addVisible(LedgerState state, List<Timeline.Entry> entries, RowView row,
                                   Map<String, String> toolNames) {
        var event = row.event();
        var position = row.position();
        var data = event.data();
        switch (event.type()) {
            case USER_MESSAGE, ASSISTANT_MESSAGE -> {
                Timeline.Role role = USER_MESSAGE.equals(event.type()) ? Timeline.Role.USER : Timeline.Role.ASSISTANT;
                if (data.path("text").isTextual()) {
                    entries.add(new Timeline.Message(position, role, data.path("text").textValue()));
                }
            }
            case TOOL_CALL -> {
                toolNames.put(data.path(TOOL_USE_ID).textValue(), data.path(TOOL_NAME).textValue());
                entries.add(progress(position, data, toolNames, Timeline.ToolStatus.STARTED));
            }
            case TOOL_RESULT -> {
                var progress = progress(position, data, toolNames, Timeline.ToolStatus.COMPLETED);
                entries.add(new Timeline.ToolProgress(position, progress.toolUseId(), progress.toolName(),
                        progress.status(), data.path("summaryText").textValue()));
            }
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
                                                   Map<String, String> toolNames, Timeline.ToolStatus status) {
        String id = data.path(TOOL_USE_ID).textValue();
        String name = data.path(TOOL_NAME).textValue();
        return new Timeline.ToolProgress(position, id, name == null ? toolNames.get(id) : name, status, null);
    }

    private record RowView(Timeline.Position position, Event event) {
    }
}
