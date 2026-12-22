package com.company.hrms.astra.server.runtime;

import com.company.hrms.astra.core.AgentRevision;
import com.company.hrms.astra.core.ApprovalRouter;
import com.company.hrms.astra.core.RevisionPinResolver;
import com.company.hrms.astra.core.SessionRuntime;
import com.company.hrms.astra.hr.revision.HrExtensionCatalog;
import com.company.hrms.astra.ledger.EventStore;
import com.company.hrms.astra.mcp.McpBridgeModelAdapter;
import com.company.hrms.astra.protocol.Aes256Gcm;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.server.identity.IdentityDirectory.Identity;
import com.company.hrms.astra.server.stream.StreamTextNotifications;
import com.company.hrms.astra.spi.hrms.HrmsGateway;
import com.company.hrms.astra.spi.model.ModelAdapter;
import com.company.hrms.astra.spi.model.ModelProviderCatalog;
import com.company.hrms.astra.spi.model.ModelToolCall;
import com.company.hrms.astra.store.db.DbContentBlobStore;
import com.company.hrms.astra.store.db.DbEventStore;
import com.company.hrms.astra.store.db.DbMcpCatalog;
import com.company.hrms.astra.store.db.WriterLease;
import com.company.hrms.astra.store.db.mapper.SessionMapper.Summary;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.time.Clock;

/** 将 GaussDB 账本和正文广播接入内核，同一副本的命令与驱动共享预演锁。 */
@Component
public final class SessionRuntimeFactory {
    private static final int LEGACY_MCP_REVISION = 1;
    private final SessionRuntime.Services ports;
    private final HrExtensionCatalog extensions;
    private final DbEventStore store;
    private final StreamTextNotifications textNotifications;

    public SessionRuntimeFactory(DbEventStore store, RevisionPinResolver versions, DbContentBlobStore blobs,
                                 ModelAdapter model, HrmsGateway gateway, Aes256Gcm cipher, StreamTextNotifications textNotifications,
                                 ApprovalRouter approvals, ObjectProvider<ModelProviderCatalog> providers,
                                 HrExtensionCatalog extensions) {
        this.extensions = extensions;
        ports = new SessionRuntime.Services(store, versions, blobs, model, providers.getIfAvailable(), gateway,
                approvals, cipher, Clock.systemUTC());
        this.store = store;
        this.textNotifications = textNotifications;
    }

    SessionRuntime bridge(SessionRuntime.Session settings, EventStore ledger, ModelToolCall proposal) {
        // 仅在首次创建事务中生成提议。审批恢复只读取首事件冻结的版本，不解析全局模型档位。
        var start = ledger.load(settings.sessionKey()).events().get(0).event().data();
        var revision = bridgeRevision(settings.agentId(), start);
        var tool = extensions.pinnedTool(start.path("toolSnapshot"));
        var revisions = McpBridgeModelAdapter.revisions(revision, tool);
        var services = new SessionRuntime.Services(ledger, revisions, ports.blobs(), new McpBridgeModelAdapter(proposal),
                null, ports.hrms(), ports.approvals(), ports.cipher(), ports.clock());
        return new SessionRuntime(settings, services);
    }

    static AgentRevision.Key bridgeRevision(String agentId, JsonNode start) {
        if (!DbMcpCatalog.MCP_ID.equals(start.path("loopId").asText())
                || !agentId.equals(start.path("agentId").asText())) {
            throw new AstraException(ErrorCode.E_LEDGER_INTEGRITY, "会话类型或场景与账本不一致");
        }
        // 仅 M7 虚拟场景允许缺少修订。真实场景丢失锁定版本时必须在加载工具前拒绝恢复。
        var revision = start.path("agentRevision");
        if (DbMcpCatalog.MCP_ID.equals(agentId) && revision.isMissingNode()) {
            return new AgentRevision.Key(agentId, LEGACY_MCP_REVISION);
        }
        if (!revision.isIntegralNumber() || !revision.canConvertToInt() || revision.intValue() <= 0) {
            throw new AstraException(ErrorCode.E_LEDGER_INTEGRITY, "MCP 会话首事件的场景修订缺失或无效");
        }
        return new AgentRevision.Key(agentId, revision.intValue());
    }

    public SessionRuntime commands(Summary session, Identity identity) {
        return open(session, identity, ports.store());
    }

    SessionRuntime leased(Summary session, Identity identity, WriterLease lease) {
        return open(session, identity, store.withLease(lease));
    }

    private SessionRuntime open(Summary session, Identity identity, EventStore store) {
        var sessionKey = session.sessionKey();
        var settings = new SessionRuntime.Session(sessionKey, session.agentId(), identity.actor(), identity.scope());
        if (DbMcpCatalog.MCP_ID.equals(session.loopId())) {
            return bridge(settings, store, null);
        }
        return new SessionRuntime(settings, new SessionRuntime.Services(store, ports.revisions(),
                ports.blobs(), ports.model(), ports.providers(), ports.hrms(), ports.approvals(), ports.cipher(), ports.clock()),
                (seq, chunks) -> textNotifications.publish(sessionKey, seq, chunks));
    }

}
