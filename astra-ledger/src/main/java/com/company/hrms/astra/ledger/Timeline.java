package com.company.hrms.astra.ledger;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

import com.fasterxml.jackson.databind.JsonNode;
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
        @JsonSubTypes.Type(value = FileArtifact.class, name = "fileArtifact"),
        @JsonSubTypes.Type(value = TodoPlan.class, name = "todoPlan"),
        @JsonSubTypes.Type(value = QuestionCard.class, name = "questionCard"),
        @JsonSubTypes.Type(value = UiView.class, name = "uiView"),
        @JsonSubTypes.Type(value = SecureCard.class, name = "secureCard")
    })
    public sealed interface Entry permits ModelNotice, Message, ToolProgress, ApprovalCard, SecureCard,
            FileArtifact, TodoPlan, QuestionCard, UiView {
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

    /** 用户或助手的可见正文。助手可附带当轮实际模型与截至回复的活跃时长。 */
    public record Message(Position position, Role role, String text, String model, Long elapsedMs) implements Entry {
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

    /** 呈递时的交付物元数据，投影时不访问文件系统。 */
    public record FileArtifact(Position position, String path, String fileName, String title, String description,
                               long sizeBytes, String mimeType, String sha256) implements Entry {}

    /** 单个任务及其在最新计划中的状态。 */
    public record Todo(String id, String title, String status) {}

    /** 同一会话只展示最后一次成功提交的完整任务列表。 */
    public record TodoPlan(Position position, List<Todo> todos) implements Entry {
        public TodoPlan {
            todos = List.copyOf(todos);
        }
    }

    /** 由冻结问题和最新决策状态组成的本人澄清卡。 */
    public record QuestionCard(Position position, String decisionId, DecisionSnapshot.Status status,
                               int revision, JsonNode questions, JsonNode response) implements Entry {
        public QuestionCard {
            questions = questions.deepCopy();
            response = response == null ? null : response.deepCopy();
        }

        @Override
        public JsonNode response() {
            return response == null ? null : response.deepCopy();
        }

        @Override
        public JsonNode questions() {
            return questions.deepCopy();
        }
    }

    /** 已通过工具校验的声明式视图，保留独立的不可变 JSON 快照。 */
    public record UiView(Position position, String viewType, String title, String subtitle, JsonNode spec) implements Entry {
        public UiView {
            spec = spec.deepCopy();
        }

        @Override
        public JsonNode spec() {
            return spec.deepCopy();
        }
    }

    /** 安全明细的占位，事件序号供经过授权的详情接口检索。 */
    public record SecureCard(Position position) implements Entry {
    }
}
