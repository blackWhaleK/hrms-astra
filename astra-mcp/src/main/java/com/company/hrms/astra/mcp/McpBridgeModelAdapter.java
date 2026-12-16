package com.company.hrms.astra.mcp;

import com.company.hrms.astra.core.AgentRevision;
import com.company.hrms.astra.core.RevisionPinResolver;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.spi.model.ModelAdapter;
import com.company.hrms.astra.spi.model.ModelMessage;
import com.company.hrms.astra.spi.model.ModelRequest;
import com.company.hrms.astra.spi.model.ModelResponse;
import com.company.hrms.astra.spi.model.ModelToolCall;
import com.company.hrms.astra.spi.tool.DeferLoading;
import com.company.hrms.astra.spi.tool.ToolDef;
import com.company.hrms.astra.spi.tool.ToolMeta;

import java.util.List;
import java.util.function.Consumer;

import static com.company.hrms.astra.store.db.DbMcpCatalog.MCP_ID;

/** 单会话不可变的本地桥。只有首笔创建事务持有调用提议，冷恢复只允许收尾。 */
public final class McpBridgeModelAdapter implements ModelAdapter {
    private static final int INTERNAL_REVISION = 1;
    private static final int STEPS = 2;
    private final ModelToolCall proposal;

    public McpBridgeModelAdapter(ModelToolCall proposal) {
        this.proposal = proposal;
    }

    public static RevisionPinResolver revisions(AgentRevision.Tool tool) {
        var definition = tool.definition();
        var meta = definition.meta();
        if (meta.readOnly() || !meta.outward()) {
            throw new AstraException(ErrorCode.E_FORBIDDEN, "专属审批会话只接受外部写工具");
        }
        // 外部客户端已明确选择了这一个工具，跳过对话模型的延迟披露，保持所有执行策略不变。
        var eager = new ToolMeta(false, meta.destructive(), true, meta.replay(), meta.sensitivity(), meta.requiredRoles(),
                meta.verifiesTools(), DeferLoading.EAGER, meta.invalidArgumentLimit());
        var selected = new ToolDef(definition.schema(), eager, definition.handler());
        var binding = new AgentRevision.Tool(selected, tool.operation());
        var revisions = new RevisionPinResolver();
        revisions.publish(new AgentRevision(new AgentRevision.Key(MCP_ID, INTERNAL_REVISION),
                new AgentRevision.Model(MCP_ID, false, STEPS), "仅处理本次受控工具申请。",
                new AgentRevision.Catalog(List.of(binding), List.of(), List.of())));
        return revisions;
    }

    @Override
    public ModelResponse respond(ModelRequest request, Consumer<String> onTextDelta) {
        if (proposal != null && request.messages().size() == 1 && request.messages().get(0) instanceof ModelMessage.User) {
            return new ModelResponse(new ModelMessage.Assistant("", List.of(proposal)),
                    ModelResponse.FinishReason.TOOL_CALLS, null);
        }
        return new ModelResponse(new ModelMessage.Assistant("申请处理已结束，请查看审批状态与回执。", List.of()),
                ModelResponse.FinishReason.STOP, null);
    }
}
