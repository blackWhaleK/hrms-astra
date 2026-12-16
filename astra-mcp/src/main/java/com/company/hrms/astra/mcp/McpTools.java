package com.company.hrms.astra.mcp;

import com.company.hrms.astra.core.AgentRevision;
import com.company.hrms.astra.core.ToolGate;
import com.company.hrms.astra.core.ToolOutputGuard;
import com.company.hrms.astra.hr.revision.HrExtensionCatalog;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.spi.model.ModelToolCall;
import com.company.hrms.astra.spi.tool.Sensitivity;
import com.company.hrms.astra.spi.tool.ToolInvocation;
import com.company.hrms.astra.spi.tool.ToolSchema;
import com.company.hrms.astra.store.db.DbExtensionCatalog;
import com.company.hrms.astra.store.db.DbMcpCatalog;
import com.company.hrms.astra.store.db.mapper.McpMapper.Outcome;
import com.company.hrms.astra.store.db.mapper.McpMapper;
import com.fasterxml.jackson.databind.JsonNode;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** 无状态工具分派。披露与执行都重新读取开关，参数校验通过前禁止产生业务副作用。 */
public final class McpTools {
    private final DbMcpCatalog catalog;
    private final HrExtensionCatalog extensions;
    private final McpMapper mapper;
    private final DbExtensionCatalog store;
    private final McpWritePort writes;
    private final McpApprovalStatus status;

    public McpTools(DbMcpCatalog catalog, HrExtensionCatalog extensions, McpMapper mapper,
                    DbExtensionCatalog store, ApprovalPorts approvals) {
        this.store = store;
        this.writes = approvals.writes();
        this.status = approvals.status();
        this.catalog = catalog;
        this.extensions = extensions;
        this.mapper = mapper;
    }

    /** 与审批账本交互的读写端口，均可跨请求共享。 */
    public record ApprovalPorts(McpWritePort writes, McpApprovalStatus status) {}

    List<ToolSchema> list(McpCaller caller) {
        boolean hasWrite = false;
        var schemas = new ArrayList<ToolSchema>();
        for (var entry : catalog.tools()) {
            if (entry.visible(caller.actor().roles())) {
                hasWrite |= !entry.meta().readOnly();
                schemas.add(resolve(entry).definition().schema());
            }
        }
        if (hasWrite || mapper.hasApprovals(caller.actor().rlzyId())) {
            schemas.add(McpApprovalStatus.SCHEMA);
        }
        return schemas;
    }

    private AgentRevision.Tool resolve(DbMcpCatalog.Entry entry) {
        var binding = extensions.currentTool(entry.toolName(), entry.revision());
        if (!binding.definition().meta().equals(entry.meta())) {
            throw new AstraException(ErrorCode.E_LEDGER_INTEGRITY, "工具策略不一致");
        }
        return binding;
    }

    CallToolResult call(McpCaller caller, JsonNode params) {
        long start = System.nanoTime();
        String name = params.path("name").asText();
        boolean poll = McpApprovalStatus.NAME.equals(name);
        var entry = poll ? null : entry(name);
        var attempt = new Attempt(caller, poll ? name : registeredName(entry),
                poll || entry != null && entry.meta().readOnly(), start);
        String raw = params.hasNonNull("arguments") ? params.get("arguments").toString() : "{}";
        Reply reply;
        try {
            if (poll) {
                reply = Reply.success(status.query(caller, raw).toString());
            } else if (entry == null || !entry.visible(caller.actor().roles())) {
                reply = Reply.error(ErrorCode.E_FORBIDDEN);
            } else if (entry.meta().readOnly()) {
                reply = read(caller, resolve(entry), raw);
            } else {
                // 首次审批与关联审计要么同时提交，要么整笔撤销。拒绝记录在回滚后独立写入。
                return store.inTransaction(() -> park(attempt, raw));
            }
        } catch (AstraException failure) {
            reply = Reply.error(failure.code());
        } catch (RuntimeException failure) {
            reply = Reply.error(ErrorCode.E_SEAM_MISSING);
        }
        return finish(attempt, reply);
    }

    private DbMcpCatalog.Entry entry(String name) {
        return catalog.tools().stream().filter(row -> row.toolName().equals(name)).findFirst().orElse(null);
    }

    private static String registeredName(DbMcpCatalog.Entry entry) {
        // 未登记的名字可能夹带任意请求数据，不写入审计。
        return entry == null ? "(unknown)" : entry.toolName();
    }

    private CallToolResult park(Attempt attempt, String raw) {
        var caller = attempt.caller();
        var entry = entry(attempt.name());
        if (entry == null || entry.meta().readOnly() || !entry.visible(caller.actor().roles())) {
            throw new AstraException(ErrorCode.E_FORBIDDEN, "写工具不可见");
        }
        var binding = resolve(entry);
        var args = ToolGate.validate(binding.definition().schema(), raw);
        String target = ToolGate.requireScope(binding, caller.actor(), caller.scope(), args);
        if (mapper.fenced(caller.actor().rlzyId(), ToolGate.fenceKey(attempt.name(), args, target))) {
            throw new AstraException(ErrorCode.E_VERIFICATION_REQUIRED, "相同申请结果未知");
        }
        var proposal = new ModelToolCall(caller.traceId(), attempt.name(), args.toString());
        var approval = writes.park(caller, proposal, entry.revision());
        return finish(attempt, new Reply(Outcome.PARKED, null, McpApprovalStatus.pending(approval).toString(),
                approval.sessionKey(), approval.decisionId()));
    }

    private CallToolResult finish(Attempt attempt, Reply reply) {
        var actor = attempt.caller().actor();
        mapper.audit(new McpMapper.Call(attempt.caller().traceId(), actor.rlzyId(), actor.deptId(),
                attempt.name(), attempt.readOnly(), reply.outcome(), reply.errorCode(), reply.session(), reply.decision(),
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - attempt.start())));
        return CallToolResult.builder().isError(reply.errorCode() != null).addTextContent(reply.text()).build();
    }

    private Reply read(McpCaller caller, AgentRevision.Tool binding, String raw) {
        var tool = binding.definition();
        var args = ToolGate.validate(tool.schema(), raw);
        ToolGate.requireScope(binding, caller.actor(), caller.scope(), args);
        var invocation = new ToolInvocation(caller.traceId(), caller.actor(), caller.traceId(), args, null);
        var result = tool.handler().execute(invocation);
        // L4 只使用 ToolDef 已验证的常量摘要，任何通道均不读取、序列化明细。
        String text = result.summaryText();
        if (tool.meta().sensitivity() == Sensitivity.L4) {
            text += "请前往 Astra Web 工作台查询并解锁查看。";
        }
        return Reply.success(ToolOutputGuard.render(tool.name(), text, result.trust(), null));
    }

    private record Attempt(McpCaller caller, String name, boolean readOnly, long start) {}

    private record Reply(Outcome outcome, String errorCode, String text, String session, String decision) {
        static Reply success(String text) {
            return new Reply(Outcome.SUCCESS, null, text, null, null);
        }

        static Reply error(ErrorCode code) {
            var outcome = switch (code) {
                case E_SEAM_MISSING, E_LEDGER_INTEGRITY, E_UNKNOWN_EVENT -> Outcome.FAILED;
                default -> Outcome.REJECTED;
            };
            return new Reply(outcome, code.name(), code.name(), null, null);
        }
    }
}
