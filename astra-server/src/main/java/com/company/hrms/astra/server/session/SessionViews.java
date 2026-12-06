package com.company.hrms.astra.server.session;

import com.company.hrms.astra.core.SessionRuntime;
import com.company.hrms.astra.hr.revision.HrExtensionCatalog;
import com.company.hrms.astra.ledger.ContentBlob;
import com.company.hrms.astra.ledger.EventStore;
import com.company.hrms.astra.ledger.LedgerSnapshot;
import com.company.hrms.astra.ledger.Trace;
import com.company.hrms.astra.ledger.TraceProjector;
import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.protocol.Aes256Gcm;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.protocol.Event;
import com.company.hrms.astra.protocol.EventTypes;
import com.company.hrms.astra.protocol.Origin;
import com.company.hrms.astra.protocol.Trust;
import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.store.pg.PgContentBlobStore;
import com.company.hrms.astra.store.pg.PgEventStore;
import com.company.hrms.astra.store.pg.mapper.SessionMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.time.Clock;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 会话所有权和只读投影的服务，两处身份验证共同保护账本及敏感明细。 */
@Service
public final class SessionViews {
    private final SessionMapper sessions;
    private final PgEventStore ledger;
    private final PgContentBlobStore blobs;
    private final HrExtensionCatalog agents;
    private final DetailsCrypto crypto;

    public SessionViews(SessionMapper sessions, PgEventStore ledger, PgContentBlobStore blobs,
                        HrExtensionCatalog agents, DetailsCrypto crypto) {
        this.sessions = sessions;
        this.ledger = ledger;
        this.blobs = blobs;
        this.agents = agents;
        this.crypto = crypto;
    }

    public SessionMapper.Summary create(Actor actor, String agentId, String title) {
        SpiChecks.text(agentId, "agentId");
        if (agents.availableAgents(actor).stream().noneMatch(agent -> agentId.equals(agent.agentId()))) {
            throw new AstraException(ErrorCode.E_FORBIDDEN, "Agent 对当前身份不可用");
        }
        var data = JsonNodeFactory.instance.objectNode().put("agentId", agentId);
        if (title != null) {
            SpiChecks.require(!title.isBlank() && title.length() <= 256, "title");
            data.put("title", title.strip());
        }
        String key = UUID.randomUUID().toString();
        var event = new Event(key, 1, EventTypes.SESSION_START, Event.MAIN_LANE, Origin.SYSTEM, Trust.TRUSTED,
                null, null, List.of(), false, data, null, actor, Clock.systemUTC().instant());
        ledger.append(new EventStore.AppendBatch(key, 0, List.of(new EventStore.PendingEvent(event, null))));
        return owned(key, actor);
    }

    public SessionMapper.Summary owned(String sessionKey, Actor actor) {
        return sessions.owned(sessionKey, actor.rlzyId())
                .orElseThrow(() -> new AstraException(ErrorCode.E_FORBIDDEN, "当前身份无权访问该会话"));
    }

    public List<SessionMapper.Summary> list(Actor actor, int limit, int offset) {
        SpiChecks.require(limit >= 1 && limit <= 100 && offset >= 0, "session.pagination");
        return sessions.listOwned(actor.rlzyId(), limit, offset);
    }

    public LedgerSnapshot snapshot(String sessionKey, Actor actor) {
        var session = owned(sessionKey, actor);
        var snapshot = ledger.load(sessionKey);
        // 会话行用于索引，账本首事件仍需与所有者和 Agent 相符，防止错误索引泄露历史明细。
        if (snapshot.events().isEmpty() || !snapshot.events().get(0).event().actor().rlzyId().equals(actor.rlzyId())
                || !snapshot.events().get(0).event().data().path("agentId").asText().equals(session.agentId())) {
            throw new AstraException(ErrorCode.E_LEDGER_INTEGRITY, "会话索引与账本归属不符");
        }
        return snapshot;
    }

    public Trace trace(String sessionKey, Actor actor) {
        var snapshot = snapshot(sessionKey, actor);
        var content = new LinkedHashMap<String, ContentBlob>();
        for (var row : snapshot.events()) {
            if (EventTypes.REQUEST_HEADER.equals(row.event().type())) {
                addBlob(content, row.event().data().path("promptSectionsBlobHash").asText());
                addBlob(content, row.event().data().path("toolSchemasBlobHash").asText());
            }
        }
        return TraceProjector.project(snapshot, content);
    }

    public JsonNode details(String sessionKey, long seq, Actor actor) {
        SpiChecks.require(seq > 0, "seq");
        var snapshot = snapshot(sessionKey, actor);
        var protectedRow = snapshot.events().stream()
                .filter(row -> row.event().seq() == seq && EventTypes.TOOL_RESULT.equals(row.event().type())
                        && row.hasEncryptedDetails())
                .findFirst().orElseThrow(() -> new AstraException(ErrorCode.E_RELATION, "事件没有受保护明细"));
        return crypto.decrypt(sessionKey, seq, protectedRow.detailsEnc());
    }

    private void addBlob(Map<String, ContentBlob> content, String hash) {
        content.computeIfAbsent(hash, key -> blobs.find(key)
                .orElseThrow(() -> new AstraException(ErrorCode.E_LEDGER_INTEGRITY, "请求内容快照缺失")));
    }

    /** 仅供授权投影使用的认证解密组件。密文绑定会话与事件序号。 */
    @org.springframework.stereotype.Component
    public static final class DetailsCrypto {
        private final Aes256Gcm cipher;
        private final ObjectMapper json;

        public DetailsCrypto(Aes256Gcm cipher, ObjectMapper json) {
            this.cipher = cipher;
            this.json = json;
        }

        JsonNode decrypt(String sessionKey, long seq, byte[] encrypted) {
            var plaintext = cipher.decrypt(encrypted, SessionRuntime.detailsAad(sessionKey, seq));
            try {
                return json.readTree(plaintext);
            } catch (IOException cause) {
                throw new AstraException(ErrorCode.E_LEDGER_INTEGRITY, "受保护明细格式无效", Map.of(), cause);
            } finally {
                Arrays.fill(plaintext, (byte) 0);
            }
        }
    }
}
