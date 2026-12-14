package com.company.hrms.astra.server.identity;

import com.company.hrms.astra.hr.revision.HrExtensionCatalog;
import com.company.hrms.astra.server.stream.SseHub;
import com.company.hrms.astra.server.identity.DevelopmentIdentities.Option;
import com.company.hrms.astra.spi.model.ModelProviderCatalog;
import com.company.hrms.astra.spi.scope.DataScope;
import com.company.hrms.astra.store.db.DbExtensionCatalog;
import com.company.hrms.astra.store.db.mapper.DecisionIndexMapper;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.Comparator;
import java.util.List;

/** 为工作台提供当前身份和 Agent 生效指针。开发态身份仅来自模拟目录。 */
@RestController
public final class MeController {
    private final HrExtensionCatalog catalog;
    private final DbExtensionCatalog versions;
    private final DevelopmentIdentities developmentIdentities;
    private final DecisionIndexMapper approvals;
    private final SseHub streams;
    private final List<ModelOption> modelProviders;
    private final String defaultModelProvider;

    public MeController(HrExtensionCatalog catalog, DbExtensionCatalog versions, DevelopmentIdentities developmentIdentities,
                        DecisionIndexMapper approvals, SseHub streams, ObjectProvider<ModelProviderCatalog> providers) {
        this.catalog = catalog;
        this.versions = versions;
        this.developmentIdentities = developmentIdentities;
        this.approvals = approvals;
        this.streams = streams;
        // 目录随进程启动冻结。只复制允许公开的三个字段，不透传底层连接配置。
        var models = providers.getIfAvailable();
        modelProviders = models == null ? List.of() : models.providers().stream()
                .sorted(Comparator.comparing(ModelProviderCatalog.Provider::providerId))
                .map(provider -> new ModelOption(provider.providerId(), provider.label(), provider.model()))
                .toList();
        defaultModelProvider = models == null ? null : models.find(null)
                .map(ModelProviderCatalog.Provider::providerId).orElse(null);
    }

    @GetMapping("/api/v1/me")
    public ResponseEntity<Profile> me(HttpServletRequest request) {
        var identity = RlzyIdentityFilter.requireIdentity(request);
        var actor = identity.actor();
        var agents = catalog.availableAgents(actor).stream()
                .flatMap(agent -> versions.activeAgent(agent.agentId()).map(active ->
                        new Agent(agent.agentId(), agent.name(), agent.description(), active.revision())).stream())
                .toList();
        var switcher = new DevSwitcher(developmentIdentities.enabled(), developmentIdentities.options());
        var profile = new Profile(actor.rlzyId(), actor.name(), actor.deptId(), actor.deptName(), actor.roles(),
                identity.managerRlzyId(), identity.scope().kind(), agents, approvals.countPending(actor.rlzyId()), switcher,
                modelProviders, defaultModelProvider);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(profile);
    }

    @GetMapping(DevelopmentIdentities.BOOTSTRAP_PATH)
    public ResponseEntity<List<Option>> developmentIdentities() {
        if (!developmentIdentities.enabled()) {
            return ResponseEntity.notFound().cacheControl(CacheControl.noStore()).build();
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(developmentIdentities.options());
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
                          DataScope.Kind dataScope, List<Agent> agents, int pendingApprovals, DevSwitcher devSwitcher,
                          List<ModelOption> modelProviders, String defaultModelProvider) {
    }

    /** 对所有身份可见的模型档位，字段白名单与网关实现相互独立。 */
    public record ModelOption(String providerId, String label, String model) {
    }

    /** 可创建会话的 Agent 与当前生效修订。 */
    public record Agent(String agentId, String name, String description, int activeRevision) {
    }

    /** 开发态模拟身份选择器。 */
    public record DevSwitcher(boolean enabled, List<Option> identities) {
    }
}
