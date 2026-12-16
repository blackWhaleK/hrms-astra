package com.company.hrms.astra.server.runtime;

import com.company.hrms.astra.core.InboxManager;
import com.company.hrms.astra.core.SessionRuntime;
import com.company.hrms.astra.hr.revision.HrExtensionCatalog;
import com.company.hrms.astra.ledger.DecisionSnapshot;
import com.company.hrms.astra.ledger.EventStore;
import com.company.hrms.astra.loop.defaultloop.DefaultLoopDriver;
import com.company.hrms.astra.mcp.McpCaller;
import com.company.hrms.astra.mcp.McpWritePort;
import com.company.hrms.astra.protocol.*;
import com.company.hrms.astra.spi.loop.StepOutcome;
import com.company.hrms.astra.spi.model.ModelToolCall;
import com.company.hrms.astra.store.db.DbEventStore;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static com.company.hrms.astra.store.db.DbMcpCatalog.MCP_ID;

/** 无状态的首次挂起入口。新行在事务提交前不可见，提交后由常规租约调度器独占续跑。 */
@Component
final class McpSessionStarter implements McpWritePort {
    private static final int MAX_ADVANCES_TO_APPROVAL = 4;
    private final DbEventStore store;
    private final HrExtensionCatalog extensions;
    private final SessionRuntimeFactory runtimes;

    McpSessionStarter(DbEventStore store, HrExtensionCatalog extensions, SessionRuntimeFactory runtimes) {
        this.store = store;
        this.extensions = extensions;
        this.runtimes = runtimes;
    }

    @Override
    public DecisionSnapshot.Request park(McpCaller caller, ModelToolCall proposal, String revision) {
        var ledger = store.forCreationTransaction();
        String key = UUID.randomUUID().toString();
        var data = JsonNodeFactory.instance.objectNode().put("agentId", MCP_ID).put("loopId", MCP_ID)
                .put("title", "[MCP] " + proposal.name());
        data.set("toolSnapshot", extensions.toolSnapshot(proposal.name(), revision));
        var start = new Event(key, 1, EventTypes.SESSION_START, Event.MAIN_LANE, Origin.SYSTEM, Trust.TRUSTED,
                null, null, List.of(), false, data, null, caller.actor(), Instant.now());
        ledger.append(new EventStore.AppendBatch(key, 0, List.of(new EventStore.PendingEvent(start, null))));
        var settings = new SessionRuntime.Session(key, MCP_ID, caller.actor(), caller.scope());
        var runtime = runtimes.bridge(settings, ledger, proposal);
        runtime.enqueue(new InboxManager.Command(MCP_ID, key, InboxManager.Kind.PROMPT, "申请执行 " + proposal.name()));
        var driver = new DefaultLoopDriver(runtime);
        // 认领、开步、单次本地提议、审批拦截。未进入挂起即撤销整个事务，禁止在此等待审批。
        for (int i = 0; i < MAX_ADVANCES_TO_APPROVAL; i++) {
            if (driver.advance() == StepOutcome.PARKED) {
                var state = runtime.snapshot().state();
                if (state.parkedTurn() != null && state.effects().isEmpty() && state.decisions().size() == 1) {
                    return state.decisions().values().iterator().next().request();
                }
                break;
            }
        }
        throw new AstraException(ErrorCode.E_VERIFICATION_REQUIRED, "未能进入审批挂起状态");
    }
}
