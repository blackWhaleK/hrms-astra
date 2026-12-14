package com.company.hrms.astra.ledger;

import com.company.hrms.astra.protocol.Origin;
import com.company.hrms.astra.protocol.Trust;
import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.List;

/** 会话的审计时间线及完整性结论，验证失败时只返回故障事件序号。 */
public record Trace(String sessionKey, IntegrityStatus integrityStatus, Long faultSeq, LedgerHead head,
                    List<Entry> entries) {
    public Trace {
        entries = List.copyOf(entries);
    }

    /** 账本摘要和所供内容寻址快照的验证结果。 */
    public enum IntegrityStatus {
        VERIFIED,
        FAILED
    }

    /** 完整事件序列中的审计元数据与可选推理请求摘要。 */
    public record Entry(EventLink event, Context context, RequestHeader request, Message message) {
    }

    /** 事件来源、因果引用与链摘要，供审计界面定位记录。 */
    public record EventLink(long seq, Instant at, String type, Origin origin, Trust trust, List<Long> sourceEventSeqs,
                            StoredEvent.Integrity integrity) {
        public EventLink {
            sourceEventSeqs = List.copyOf(sourceEventSeqs);
        }
    }

    /** 事件发生时的锁定回合、步骤及关联工具或审批。 */
    public record Context(Integer turn, Integer step, Integer agentRevision, boolean taint, String toolUseId,
                          String decisionId, String toolName, String trigger, String endReason,
                          DecisionSnapshot.Status decisionStatus, Integer fromRevision, ModelSelection modelSelection) {
    }

    /** 新回合实际选档或收件箱拒绝原因，不含原消息与连接参数。 */
    public record ModelSelection(String requestedModelProvider, String modelProvider, String model,
                                 boolean modelFallback, String errorCode, String commandId) {
    }

    /** 推理请求哈希、可见工具和可选内容快照。 */
    public record RequestHeader(String agentId, int agentRevision, Hashes hashes, List<PromptPart> promptSections,
                                List<String> disclosedTools, List<LoadedSkill> loadedSkills,
                                List<ToolSchemaView> toolSchemas, String model, String modelProvider,
                                Boolean streamingEnabled, Usage usage, MessageContext messages) {
        public RequestHeader {
            promptSections = List.copyOf(promptSections);
            disclosedTools = List.copyOf(disclosedTools);
            loadedSkills = List.copyOf(loadedSkills);
            toolSchemas = List.copyOf(toolSchemas);
        }
    }

    /** 已落账的网关实际用量，缺省表示本次请求没有用量记录。 */
    public record Usage(long inputTokens, long outputTokens, long settledSeq) {
    }

    /** 消息从最近的压缩摘要开始，截止于请求之前。事件行共用安全正文，避免每步重复传输历史。 */
    public record MessageContext(long fromSeq, boolean compaction) {
    }

    /** 可展示的上下文消息，仅保留正文和工具引用。 */
    public record Message(MessageRole role, String text, List<ToolReference> tools) {
        public Message {
            tools = List.copyOf(tools);
        }
    }

    /** 模型上下文中的消息角色。 */
    public enum MessageRole {
        USER, ASSISTANT, TOOL
    }

    /** 调用关联所需的最小字段。 */
    public record ToolReference(String toolUseId, String toolName) {
    }

    /** 请求整体摘要和供审计按需加载的内容寻址引用。 */
    public record Hashes(String promptPrefixHash, String fullPromptHash, String toolSchemaHash,
                         String promptSectionsBlobHash, String toolSchemasBlobHash) {
    }

    /** 保留每段来源、修订和摘要，供分段检视与 Diff。 */
    public record PromptPart(String name, String source, String revision, String sha256, String text) {
    }

    /** 随该步请求披露的技能身份及版本。 */
    public record LoadedSkill(String skillId, String revision) {
    }

    /** 模型实际看到的工具 Schema，不包含执行体。 */
    public record ToolSchemaView(String name, String description, JsonNode inputSchema) {
        public ToolSchemaView {
            inputSchema = inputSchema == null ? null : inputSchema.deepCopy();
        }

        @Override
        public JsonNode inputSchema() {
            return inputSchema == null ? null : inputSchema.deepCopy();
        }
    }
}
