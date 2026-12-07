package com.company.hrms.astra.server.admin;

import com.company.hrms.astra.hr.revision.HrExtensionCatalog;
import com.company.hrms.astra.hr.revision.HrExtensionCatalog.AgentDraft;
import com.company.hrms.astra.hr.revision.HrExtensionCatalog.AgentPreview;
import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.store.pg.PgExtensionCatalog;
import com.company.hrms.astra.store.pg.PgExtensionCatalog.AgentHeader;
import com.company.hrms.astra.store.pg.PgExtensionCatalog.ModelSettings;
import com.company.hrms.astra.store.pg.mapper.AdminCatalogMapper.DraftEdit;
import com.company.hrms.astra.store.pg.mapper.AdminCatalogMapper.Entry;
import com.company.hrms.astra.store.pg.mapper.AdminCatalogMapper.NewDraft;
import com.company.hrms.astra.store.pg.mapper.AdminCatalogMapper.RevisionInfo;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import static com.company.hrms.astra.server.identity.RlzyIdentityFilter.requireIdentity;
import static com.company.hrms.astra.store.pg.PgExtensionCatalog.ConfigType.AGENT;

/** Agent 编排、版本预览和生效指针管理。当前管理员身份由入口过滤器绑定。 */
@RestController
@RequestMapping("/api/v1/admin/agents")
public final class AdminAgentController {
    private static final int MAX_DESCRIPTION = 512;
    private static final int MAX_MODEL_NAME = 128;
    private static final int MAX_PERSONA = 64 * 1024;
    private static final int DEFAULT_TOKEN_BUDGET = 32_000;
    private static final Set<String> ROLES = Set.of("ADMIN", "HRBP", "MANAGER", "EMPLOYEE");
    private final AdminCatalog admin;
    private final HrExtensionCatalog catalog;
    private final PgExtensionCatalog store;
    private final ObjectMapper json;

    public AdminAgentController(AdminCatalog admin, HrExtensionCatalog catalog, PgExtensionCatalog store, ObjectMapper json) {
        this.admin = admin;
        this.catalog = catalog;
        this.store = store;
        this.json = json;
    }

    @GetMapping
    public List<Entry> list() {
        return admin.entries(AGENT);
    }

    @GetMapping("/{id}")
    public Entry get(@PathVariable String id) {
        return admin.entry(AGENT, id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Entry create(@RequestBody Create input, HttpServletRequest request) {
        SpiChecks.require(input.allowedRoles() != null && !input.allowedRoles().isEmpty()
                && ROLES.containsAll(input.allowedRoles()), "allowedRoles");
        SpiChecks.require(input.description() == null || input.description().length() <= MAX_DESCRIPTION, "description");
        new AgentHeader(input.id(), input.name(), input.description(), input.allowedRoles());
        return admin.create(AGENT, new NewDraft(input.id(), input.name(), input.description(), input.allowedRoles(),
                draftJson(input.draft()), requireIdentity(request).actor().rlzyId()));
    }

    @PutMapping("/{id}/draft")
    public Entry save(@PathVariable String id, @RequestBody Edit input, HttpServletRequest request) {
        return admin.save(AGENT, new DraftEdit(id, draftJson(input.draft()), input.expectedUpdatedAt(),
                requireIdentity(request).actor().rlzyId()));
    }

    @PostMapping("/{id}/preview-prompt")
    public AgentPreview preview(@PathVariable String id, @RequestBody Draft input, HttpServletRequest request) {
        input.check();
        var row = admin.entry(AGENT, id);
        return catalog.preview(toDraft(row, input), requireIdentity(request).actor(), Clock.systemUTC());
    }

    @PostMapping("/{id}/publish")
    public Entry publish(@PathVariable String id, @RequestBody AdminCatalog.Publish input, HttpServletRequest request) {
        return admin.publish(AGENT, id, input, requireIdentity(request).actor().rlzyId(), source -> {
            var draft = json.convertValue(source.entry().draft(), Draft.class);
            draft.check();
            return catalog.publishManagedAgent(toDraft(source.entry(), draft), source.publication());
        });
    }

    @PostMapping("/{id}/toggle")
    public Entry toggle(@PathVariable String id, @RequestBody AdminCatalog.Toggle input, HttpServletRequest request) {
        SpiChecks.require(input.enabled() != null, "enabled");
        String rlzyId = requireIdentity(request).actor().rlzyId();
        var change = new AdminCatalog.Change(id, input.expectedUpdatedAt(), rlzyId, "TOGGLE",
                JsonNodeFactory.instance.objectNode().put("enabled", input.enabled()));
        return admin.change(AGENT, change, () -> {
            var row = admin.entry(AGENT, id);
            if (input.enabled() && row.activeRevision() > 0) {
                revision(id, row.activeRevision());
            }
            catalog.setAgentEnabled(id, input.enabled(), rlzyId);
        });
    }

    @PostMapping("/{id}/rollback")
    public Entry rollback(@PathVariable String id, @RequestBody AdminCatalog.Rollback input, HttpServletRequest request) {
        String rlzyId = requireIdentity(request).actor().rlzyId();
        var change = new AdminCatalog.Change(id, input.expectedUpdatedAt(), rlzyId, "ROLLBACK",
                JsonNodeFactory.instance.objectNode().put("revision", input.revision()));
        return admin.change(AGENT, change, () -> {
            revision(id, input.revision());
            catalog.activateAgent(id, input.revision(), rlzyId);
        });
    }

    @GetMapping("/{id}/revisions")
    public List<RevisionInfo> revisions(@PathVariable String id) {
        return admin.revisions(AGENT, id);
    }

    @GetMapping("/{id}/revisions/{number}")
    public Revision revision(@PathVariable String id, @PathVariable int number) {
        SpiChecks.require(number > 0, "revision");
        var version = store.agent(id, number).orElseThrow(AdminCatalog::missing);
        var spec = version.spec();
        return new Revision(number, spec.model(), spec.persona(), spec.boundSkills(), catalog.historicalPreview(version));
    }

    @GetMapping("/{id}/diff")
    public AdminCatalog.Diff<Revision> diff(@PathVariable String id, @RequestParam int from, @RequestParam int to) {
        return new AdminCatalog.Diff<>(revision(id, from), revision(id, to));
    }

    private JsonNode draftJson(Draft input) {
        SpiChecks.require(input != null, "draft");
        input.check();
        return json.valueToTree(input);
    }

    private AgentDraft toDraft(Entry row, Draft input) {
        var header = new AgentHeader(row.id(), row.name(), row.description(), row.allowedRoles());
        var frozen = store.agent(row.id(), row.activeRevision()).map(version -> version.spec().model());
        var model = new ModelSettings(input.primaryModel(), frozen.map(ModelSettings::fastModel).orElse(null),
                frozen.map(ModelSettings::compactionModel).orElse(null), input.maxSteps(),
                frozen.map(ModelSettings::maxTokens).orElse(DEFAULT_TOKEN_BUDGET),
                frozen.map(ModelSettings::contextWindow).orElse(DEFAULT_TOKEN_BUDGET), input.streaming());
        return new AgentDraft(header, model, input.persona(), input.tools(), input.skills());
    }

    /** Agent 目录元数据及第一份草稿。 */
    public record Create(String id, String name, String description, List<String> allowedRoles, Draft draft) {
    }

    /** 草稿保存使用读取时返回的数据库时间。 */
    public record Edit(Instant expectedUpdatedAt, Draft draft) {
    }

    /** 当前运行时消费的模型选项及草稿绑定。 */
    public record Draft(String persona, String primaryModel, Integer maxSteps, Boolean streaming,
                        List<String> tools, List<String> skills) {
        void check() {
            AdminCatalog.text(persona, MAX_PERSONA, "persona");
            AdminCatalog.text(primaryModel, MAX_MODEL_NAME, "primaryModel");
            SpiChecks.require(maxSteps != null && maxSteps > 0 && streaming != null, "model");
            SpiChecks.names(tools, "tools");
            SpiChecks.names(skills, "skills");
        }
    }

    /** 历史修订的完整比较视图。 */
    public record Revision(int revision, ModelSettings model, String persona, JsonNode boundSkills, AgentPreview preview) {
    }
}
