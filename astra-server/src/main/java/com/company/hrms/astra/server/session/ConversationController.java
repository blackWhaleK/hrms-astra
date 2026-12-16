package com.company.hrms.astra.server.session;

import com.company.hrms.astra.core.InboxManager;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.server.identity.RlzyIdentityFilter;
import com.company.hrms.astra.server.runtime.SessionRunner;
import com.company.hrms.astra.server.runtime.SessionRuntimeFactory;
import com.company.hrms.astra.server.stream.SseHub;
import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.store.db.DbMcpCatalog;
import com.company.hrms.astra.store.db.mapper.SessionMapper.RunState;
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
import java.util.Map;

/** 会话输入、取消和 SSE 接口。写入面只提交命令，推理由后台调度器推进。 */
@RestController
@RequestMapping("/api/v1/sessions/{id}")
public final class ConversationController {
    private final SessionViews views;
    private final SessionRuntimeFactory runtimes;
    private final SessionRunner runner;
    private final SseHub streams;

    public ConversationController(SessionViews views, SessionRuntimeFactory runtimes, SessionRunner runner, SseHub streams) {
        this.views = views;
        this.runtimes = runtimes;
        this.runner = runner;
        this.streams = streams;
    }

    @PostMapping("/messages")
    public ResponseEntity<Accepted> messages(@PathVariable String id, @RequestBody Message body, HttpServletRequest request) {
        var identity = RlzyIdentityFilter.requireIdentity(request);
        var session = views.owned(id, identity.actor());
        requireConversation(session.loopId());
        var kind = body.kind();
        if (kind == null) {
            kind = session.runState() == RunState.IDLE ? InboxManager.Kind.PROMPT : InboxManager.Kind.FOLLOW_UP;
        }
        SpiChecks.require(body.clientId() != null && body.clientId().length() <= 64, "clientId");
        SpiChecks.require(body.commandId() != null && body.commandId().length() <= 64, "commandId");
        var command = new InboxManager.Command(body.clientId(), body.commandId(), kind, body.text(), body.modelProvider());
        boolean accepted = runtimes.commands(session, identity).enqueue(command);
        runner.wake(session.sessionKey(), trace(request));
        return ResponseEntity.accepted().body(new Accepted(accepted));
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

    /** 只读对话输入及客户端幂等键。 */
    public record Message(String text, InboxManager.Kind kind, String clientId, String commandId, String modelProvider) {
    }

    /** 标识 inbox 是否接收了一条新命令。 */
    public record Accepted(boolean accepted) {
    }

    /** 标识是否找到活跃回合并记录取消请求。 */
    public record Cancelled(boolean requested) {
    }
}
