package com.company.hrms.astra.server.identity;

import com.company.hrms.astra.hr.gateway.MockHrmsGateway;
import com.company.hrms.astra.hr.revision.HrExtensionCatalog;
import com.company.hrms.astra.server.stream.SseHub;
import com.company.hrms.astra.spi.hrms.HrmsGateway;
import com.company.hrms.astra.spi.scope.DataScope;
import com.company.hrms.astra.store.pg.PgExtensionCatalog;
import com.company.hrms.astra.store.pg.mapper.DecisionIndexMapper;
import com.company.hrms.astra.store.pg.mapper.MockHrmsDataMapper;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;

import java.util.List;
import java.util.Optional;

/** 为工作台提供当前身份和 Agent 生效指针。开发态身份仅来自模拟目录。 */
@RestController
public final class MeController {
    private final HrExtensionCatalog catalog;
    private final PgExtensionCatalog versions;
    private final HrmsGateway gateway;
    private final MockHrmsDataMapper mockDirectory;
    private final DecisionIndexMapper approvals;
    private final SseHub streams;
    private final boolean devSwitcher;

    public MeController(HrExtensionCatalog catalog, PgExtensionCatalog versions, HrmsGateway gateway,
                        MockHrmsDataMapper mockDirectory, DecisionIndexMapper approvals, SseHub streams,
                        @Value("${astra.identity.dev-switcher-enabled:false}") boolean devSwitcher) {
        this.catalog = catalog;
        this.versions = versions;
        this.gateway = gateway;
        this.mockDirectory = mockDirectory;
        this.approvals = approvals;
        this.streams = streams;
        this.devSwitcher = devSwitcher && gateway instanceof MockHrmsGateway;
    }

    @GetMapping("/api/v1/me")
    public Profile me(HttpServletRequest request) {
        var identity = RlzyIdentityFilter.requireIdentity(request);
        var actor = identity.actor();
        var agents = catalog.availableAgents(actor).stream()
                .flatMap(agent -> versions.activeAgent(agent.agentId()).map(active ->
                        new Agent(agent.agentId(), agent.name(), agent.description(), active.revision())).stream())
                .toList();
        var options = devSwitcher ? mockDirectory.findAllEmployeeIds().stream().map(gateway::getIdentity)
                .flatMap(Optional::stream).map(item -> new Option(item.rlzyId(), item.name())).toList() : List.<Option>of();
        return new Profile(actor.rlzyId(), actor.name(), actor.deptId(), actor.deptName(), actor.roles(),
                identity.managerRlzyId(), identity.scope().kind(), agents, approvals.countPending(actor.rlzyId()), new DevSwitcher(devSwitcher, options));
    }

    @GetMapping(value = "/api/v1/me/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> stream(HttpServletRequest request) throws IOException {
        var actor = RlzyIdentityFilter.requireIdentity(request).actor();
        var emitter = streams.openApprovals(actor, (String) request.getAttribute(RlzyIdentityFilter.TRACE_ID));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("X-Accel-Buffering", "no").body(emitter);
    }

    /** 当前身份、可发现能力及可作答待办的 HTTP 视图。 */
    public record Profile(@JsonProperty("rlzy_id") String rlzyId, String name, String deptId, String deptName,
                          List<String> roles, @JsonProperty("manager_rlzy_id") String managerRlzyId,
                          DataScope.Kind dataScope, List<Agent> agents, int pendingApprovals, DevSwitcher devSwitcher) {
    }

    /** 可创建会话的 Agent 与当前生效修订。 */
    public record Agent(String agentId, String name, String description, int activeRevision) {
    }

    /** 开发态模拟身份选择器。 */
    public record DevSwitcher(boolean enabled, List<Option> identities) {
    }

    /** 模拟身份简表。 */
    public record Option(@JsonProperty("rlzy_id") String rlzyId, String name) {
    }
}
