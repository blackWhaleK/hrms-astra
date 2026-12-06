package com.company.hrms.astra.server.session;

import com.company.hrms.astra.ledger.Timeline;
import com.company.hrms.astra.ledger.TimelineProjector;
import com.company.hrms.astra.ledger.Trace;
import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.server.identity.RlzyIdentityFilter;
import com.company.hrms.astra.store.pg.mapper.SessionMapper;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.List;

/** 会话管理与只读 HTTP 投影，在读取账本和解密之前验证所有权。 */
@RestController
@RequestMapping("/api/v1/sessions")
public final class SessionController {
    private final SessionViews views;

    public SessionController(SessionViews views) {
        this.views = views;
    }

    @PostMapping
    public ResponseEntity<SessionMapper.Summary> create(@RequestBody Create body, HttpServletRequest request) {
        var session = views.create(actor(request), body.agentId(), body.title());
        return ResponseEntity.created(URI.create("/api/v1/sessions/" + session.sessionKey())).body(session);
    }

    @GetMapping
    public List<SessionMapper.Summary> list(@RequestParam(defaultValue = "50") int limit,
                                            @RequestParam(defaultValue = "0") int offset, HttpServletRequest request) {
        return views.list(actor(request), limit, offset);
    }

    @GetMapping("/{id}")
    public SessionMapper.Summary get(@PathVariable String id, HttpServletRequest request) {
        return views.owned(id, actor(request));
    }

    @GetMapping("/{id}/timeline")
    public Timeline timeline(@PathVariable String id, HttpServletRequest request) {
        return TimelineProjector.project(views.snapshot(id, actor(request)));
    }

    @GetMapping("/{id}/trace")
    public ResponseEntity<Trace> trace(@PathVariable String id, HttpServletRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(views.trace(id, actor(request)));
    }

    @GetMapping("/{id}/details/{seq}")
    public ResponseEntity<Details> details(@PathVariable String id, @PathVariable long seq, HttpServletRequest request) {
        var result = new Details(seq, views.details(id, seq, actor(request)));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }

    static Actor actor(HttpServletRequest request) {
        return RlzyIdentityFilter.requireIdentity(request).actor();
    }

    /** 创建会话的请求体。 */
    public record Create(String agentId, String title) {
    }

    /** 本人专用的加密详情响应。 */
    public record Details(long seq, JsonNode uiDetails) {
    }
}
