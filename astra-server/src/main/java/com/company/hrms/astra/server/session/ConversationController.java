package com.company.hrms.astra.server.session;

import com.company.hrms.astra.core.InboxManager;
import com.company.hrms.astra.ledger.DecisionSnapshot;
import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.server.identity.RlzyIdentityFilter;
import com.company.hrms.astra.server.runtime.SessionRunner;
import com.company.hrms.astra.server.runtime.SessionRuntimeFactory;
import com.company.hrms.astra.server.stream.SseHub;
import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.store.db.DbEventStore;
import com.company.hrms.astra.store.db.DbMcpCatalog;
import com.company.hrms.astra.store.db.mapper.SessionMapper.RunState;
import com.company.hrms.astra.workspace.effect.LocalEffectLedger;
import com.company.hrms.astra.workspace.format.WorkspaceDocuments;
import com.company.hrms.astra.workspace.sandbox.UserSandbox;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 会话输入、取消和 SSE 接口。写入面只提交命令，推理由后台调度器推进。 */
@RestController
@RequestMapping("/api/v1/sessions/{id}")
public final class ConversationController {
    private static final int MAX_ATTACHMENTS = 20;
    private final SessionViews views;
    private final SessionRuntimeFactory runtimes;
    private final SessionRunner runner;
    private final SseHub streams;
    private final UserSandbox sandbox;

    public ConversationController(SessionViews views, SessionRuntimeFactory runtimes, SessionRunner runner,
                                  SseHub streams, UserSandbox sandbox) {
        this.sandbox = sandbox;
        this.views = views;
        this.runtimes = runtimes;
        this.runner = runner;
        this.streams = streams;
    }

    @PostMapping("/messages")
    public ResponseEntity<Accepted> messages(@PathVariable String id, @RequestBody Message body, HttpServletRequest request)
            throws IOException {
        var identity = RlzyIdentityFilter.requireIdentity(request);
        var session = views.owned(id, identity.actor());
        requireConversation(session.loopId());
        var kind = body.kind();
        if (kind == null) {
            kind = session.runState() == RunState.IDLE ? InboxManager.Kind.PROMPT : InboxManager.Kind.FOLLOW_UP;
        }
        SpiChecks.require(body.clientId() != null && body.clientId().length() <= 64, "clientId");
        SpiChecks.require(body.commandId() != null && body.commandId().length() <= 64, "commandId");
        var command = new InboxManager.Command(body.clientId(), body.commandId(), kind,
                withAttachments(body, identity.actor()), body.modelProvider());
        boolean accepted = runtimes.commands(session, identity).enqueue(command);
        runner.wake(session.sessionKey(), trace(request));
        return ResponseEntity.accepted().body(new Accepted(accepted));
    }

    private String withAttachments(Message body, Actor actor) throws IOException {
        if (body.attachments() == null || body.attachments().isEmpty()) {
            return body.text();
        }
        // 先限制单条消息的路径数量，避免批量探测占用共享盘。
        SpiChecks.require(body.attachments().size() <= MAX_ATTACHMENTS, "attachments");
        var home = sandbox.home(actor);
        var summary = JsonNodeFactory.instance.objectNode();
        var items = summary.putArray("attachments");
        // 仅记录文件元数据，正文须经当前场景的工具授权后按需读取。
        for (String path : body.attachments()) {
            var file = WorkspaceDocuments.file(home, path);
            items.addObject().put("path", home.relative(file)).put("fileName", file.getFileName().toString())
                    .put("sizeBytes", Files.size(file)).put("format", LocalEffectLedger.extension(file));
        }
        return Objects.toString(body.text(), "") + "\n\n" + summary;
    }

    @PostMapping("/questions/{decisionId}/answer")
    public QuestionResult answer(@PathVariable String id, @PathVariable String decisionId,
                                 @RequestBody ObjectNode input, HttpServletRequest request) {
        var identity = RlzyIdentityFilter.requireIdentity(request);
        var session = views.owned(id, identity.actor());
        requireConversation(session.loopId());
        var revision = input.remove("expectedRevision");
        SpiChecks.require(revision != null && revision.isIntegralNumber() && revision.canConvertToInt(), "expectedRevision");
        var action = input.remove("action");
        boolean skip = action != null && "SKIP".equals(action.textValue());
        SpiChecks.require(skip ? input.isEmpty() : action != null && "ANSWER".equals(action.textValue()), "action");
        try {
            // 内核在同一账本更新内核验 USER_QUESTION、本人、修订和选项。DbEventStore 提交后广播 WAKE。
            var decision = runtimes.commands(session, identity).answerQuestion(decisionId, identity.actor(),
                    revision.intValue(), skip ? null : input);
            return new QuestionResult(decisionId, decision.revision(), decision.status());
        } catch (AstraException failure) {
            if (failure.detail().containsKey(DbEventStore.HEAD_MOVED)) {
                throw new AstraException(ErrorCode.E_VERIFICATION_REQUIRED, "提问已变化，请刷新后作答", Map.of(), failure);
            }
            throw failure;
        }
    }

    @PostMapping("/cancel")
    public ResponseEntity<Cancelled> cancel(@PathVariable String id, HttpServletRequest request) {
        var identity = RlzyIdentityFilter.requireIdentity(request);
        var session = views.owned(id, identity.actor());
        requireConversation(session.loopId());
        boolean requested = runtimes.commands(session, identity).cancel();
        if (requested) {
            runner.wake(session.sessionKey(), trace(request));
        }
        return ResponseEntity.accepted().body(new Cancelled(requested));
    }

    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> stream(@PathVariable String id, @RequestParam(defaultValue = "0") long after,
                                              @RequestHeader(name = "Last-Event-ID", required = false) String last,
                                              HttpServletRequest request) throws IOException {
        SpiChecks.require(after >= 0, "after");
        var emitter = streams.open(id, SessionController.actor(request), cursor(after, last), trace(request));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("X-Accel-Buffering", "no").body(emitter);
    }

    private static void requireConversation(String loopId) {
        // MCP 会话只允许原审批链推进，禁止通过 Web 追问或取消改变既定申请。
        if (DbMcpCatalog.MCP_ID.equals(loopId)) {
            throw new AstraException(ErrorCode.E_FORBIDDEN, "MCP 会话仅供查看");
        }
    }

    private static long cursor(long after, String last) {
        if (last == null || last.isBlank()) {
            return after;
        }
        try {
            long previous = Long.parseLong(last);
            SpiChecks.require(previous >= 0, "Last-Event-ID");
            return Math.max(after, previous);
        } catch (NumberFormatException cause) {
            throw new AstraException(ErrorCode.E_RELATION, "SSE 游标无效", Map.of(), cause);
        }
    }

    private static String trace(HttpServletRequest request) {
        return (String) request.getAttribute(RlzyIdentityFilter.TRACE_ID);
    }

    /** 只回传持久化后的决策修订和状态，答案留在本人会话。 */
    public record QuestionResult(String decisionId, int revision, DecisionSnapshot.Status status) {
    }

    /** 对话输入、工作区附件相对路径及客户端幂等键。 */
    public record Message(String text, InboxManager.Kind kind, String clientId, String commandId, String modelProvider,
                          List<String> attachments) {
    }

    /** 标识 inbox 是否接收了一条新命令。 */
    public record Accepted(boolean accepted) {
    }

    /** 标识是否找到活跃回合并记录取消请求。 */
    public record Cancelled(boolean requested) {
    }
}
