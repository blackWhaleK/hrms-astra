package com.company.hrms.astra.ledger;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

import java.time.Instant;
import java.util.List;

/** 已验证会话的前端对话时间轴，仅携带渲染需要的安全字段。 */
public record Timeline(String sessionKey, List<Entry> entries) {
    public Timeline {
        entries = List.copyOf(entries);
    }

    /** 时间轴项目共享事件位置，利用类型区分渲染方式。 */
    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
    @JsonSubTypes({
        @JsonSubTypes.Type(value = Message.class, name = "message"),
        @JsonSubTypes.Type(value = ToolProgress.class, name = "toolProgress"),
        @JsonSubTypes.Type(value = ApprovalCard.class, name = "approval"),
        @JsonSubTypes.Type(value = SecureCard.class, name = "secureCard")
    })
    public sealed interface Entry permits Message, ToolProgress, ApprovalCard, SecureCard {
        Position position();
    }

    /** 可直接用于前端跳转或恢复订阅的事件位置。 */
    public record Position(long seq, Instant at) {
    }

    /** 用户或助手的可见正文。 */
    public record Message(Position position, Role role, String text) implements Entry {
    }

    /** 对话气泡的可见发送者。 */
    public enum Role {
        USER,
        ASSISTANT
    }

    /** 工具执行进度的可见阶段。 */
    public enum ToolStatus {
        STARTED,
        COMPLETED
    }

    /** 相同 toolUseId 的调用和完成事件可关联为一张工具进度卡。 */
    public record ToolProgress(Position position, String toolUseId, String toolName, ToolStatus status,
                               String summaryText) implements Entry {
    }

    /** 展示原始审批位置与最新状态，只携带安全审批摘要。 */
    public record ApprovalCard(Position position, String decisionId, String toolName, String summary,
                               DecisionSnapshot.Status status, int revision) implements Entry {
    }

    /** 安全明细的占位，事件序号供经过授权的详情接口检索。 */
    public record SecureCard(Position position) implements Entry {
    }
}
