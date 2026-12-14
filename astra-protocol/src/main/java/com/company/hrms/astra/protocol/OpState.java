package com.company.hrms.astra.protocol;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** op.state 寄存器的不可变快照，供回合恢复时读取锁定版本与调用进度。 */
public record OpState(int turn, int step, int pinnedAgentRevision, Control control, boolean taint, Phase phase,
                      @JsonInclude(JsonInclude.Include.NON_NULL) ModelPin modelPin) {

    public OpState(int turn, int step, int pinnedAgentRevision, Control control, boolean taint, Phase phase) {
        this(turn, step, pinnedAgentRevision, control, taint, phase, null);
    }

    public static final String REGISTER = "op.state";
    public static final String REGISTER_KEY = Event.MAIN_LANE;

    public OpState {
        ProtocolFields.require(turn > 0, "turn");
        ProtocolFields.require(step >= 0, "step");
        ProtocolFields.require(pinnedAgentRevision > 0, "pinnedAgentRevision");
        ProtocolFields.require(control != null, "control");
        ProtocolFields.require(phase != null, "phase");
    }

    /** 可持久化的回合控制信号，恢复时继续尊重已收到的取消请求。 */
    public record Control(ControlStatus status) {
        public Control {
            ProtocolFields.require(status != null, "control.status");
        }
    }

    /** 回合的控制状态及其固定 JSON 值。 */
    public enum ControlStatus {
        @JsonProperty("running") RUNNING,
        @JsonProperty("cancel_requested") CANCEL_REQUESTED
    }

    /** 程序计数器的阶段，仅工具阶段携带待恢复的调用批次。 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Phase(PhaseKind kind, ToolBatch batch) {
        public Phase {
            ProtocolFields.require(kind != null, "phase.kind");
            ProtocolFields.require((kind == PhaseKind.TOOLS) == (batch != null), "phase.batch");
        }
    }

    /** 可恢复的运行阶段及其固定 JSON 值。 */
    public enum PhaseKind {
        @JsonProperty("checkpoint") CHECKPOINT,
        @JsonProperty("model") MODEL,
        @JsonProperty("tools") TOOLS,
        @JsonProperty("compaction") COMPACTION,
        @JsonProperty("failure") FAILURE
    }

    /** 保持模型给出的调用顺序，每个 toolUseId 在当前批次中唯一。 */
    public record ToolBatch(List<ToolCall> calls) {
        public ToolBatch {
            ProtocolFields.require(calls != null && !calls.isEmpty(), "phase.batch.calls");
            Set<String> toolUseIds = new HashSet<>();
            for (ToolCall call : calls) {
                ProtocolFields.require(call != null && toolUseIds.add(call.toolUseId()), "toolUseId");
            }
            calls = List.copyOf(calls);
        }
    }

    /** 恢复单个工具调用所需的状态和审批关联。 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ToolCall(String toolUseId, String name, ToolStatus status, String decisionId) {
        public ToolCall {
            ProtocolFields.requireText(toolUseId, "toolUseId");
            ProtocolFields.requireText(name, "name");
            ProtocolFields.require(status != null, "status");
            if (status == ToolStatus.AWAITING_APPROVAL || decisionId != null) {
                ProtocolFields.requireText(decisionId, "decisionId");
            }
        }
    }

    /** 批次内单次工具调用的恢复状态及其固定 JSON 值。 */
    public enum ToolStatus {
        @JsonProperty("pending") PENDING,
        @JsonProperty("awaiting_approval") AWAITING_APPROVAL,
        @JsonProperty("completed") COMPLETED
    }
}
