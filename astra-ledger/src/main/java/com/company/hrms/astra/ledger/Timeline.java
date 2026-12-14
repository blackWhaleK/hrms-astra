package com.company.hrms.astra.ledger;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

import java.time.Instant;
import java.util.List;

/** 已验证会话的前端对话时间轴，仅携带渲染需要的安全字段。 */
public record Timeline(String sessionKey, List<Entry> entries, long headSeq, RunState runState,
                       List<RevisionChange> revisionChanges) {
    public Timeline {
        entries = List.copyOf(entries);
        revisionChanges = List.copyOf(revisionChanges);
    }

    /** 时间轴项目共享事件位置，利用类型区分渲染方式。 */
    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
    @JsonSubTypes({
        @JsonSubTypes.Type(value = ModelNotice.class, name = "modelNotice"),
        @JsonSubTypes.Type(value = Message.class, name = "message"),
        @JsonSubTypes.Type(value = ToolProgress.class, name = "toolProgress"),
        @JsonSubTypes.Type(value = ApprovalCard.class, name = "approval"),
        @JsonSubTypes.Type(value = SecureCard.class, name = "secureCard")
    })
    public sealed interface Entry permits ModelNotice, Message, ToolProgress, ApprovalCard, SecureCard {
        Position position();
    }

    /** 可直接用于前端跳转或恢复订阅的事件位置。 */
    public record Position(long seq, Instant at) {
    }

    /** 与时间轴链头属于同一个账本快照的会话状态。 */
    public enum RunState {
        IDLE, RUNNING, PARKED
    }

    /** 仅记录新回合采用不同助手修订的位置。 */
    public record RevisionChange(Position position, int fromRevision, int toRevision) {
    }

    /** 仅供界面显示的选档提示，不参与模型上下文。 */
    public record ModelNotice(Position position, String text) implements Entry {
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
                               String summaryText, List<PolicyCitation> citations) implements Entry {
        public ToolProgress {
            citations = List.copyOf(citations);
        }
    }

    /** 已落账的可见制度引用，只携带出处与正文片段。 */
    public record PolicyCitation(String title, String sectionPath, String version, String content) {
    }

    /** 展示原始审批位置与最新状态，只携带安全审批摘要。 */
    public record ApprovalCard(Position position, String decisionId, String toolName, String summary,
                               DecisionSnapshot.Status status, int revision) implements Entry {
    }

    /** 安全明细的占位，事件序号供经过授权的详情接口检索。 */
    public record SecureCard(Position position) implements Entry {
    }
}
