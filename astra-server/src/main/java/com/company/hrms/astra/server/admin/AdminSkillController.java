package com.company.hrms.astra.server.admin;

import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.spi.skill.ActivationMode;
import com.company.hrms.astra.spi.skill.SkillDef;
import com.company.hrms.astra.store.pg.PgExtensionCatalog;
import com.company.hrms.astra.store.pg.PgExtensionCatalog.SkillVersion;
import com.company.hrms.astra.store.pg.mapper.AdminCatalogMapper;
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

import java.time.Instant;
import java.util.List;

import static com.company.hrms.astra.server.identity.RlzyIdentityFilter.requireIdentity;
import static com.company.hrms.astra.store.pg.PgExtensionCatalog.ConfigType.SKILL;

/** 维护可供后续 Agent 发布绑定的版本化 Skill。 */
@RestController
@RequestMapping("/api/v1/admin/skills")
public final class AdminSkillController {
    private static final int MAX_DESCRIPTION = 1024;
    private static final int MAX_MARKDOWN = 128 * 1024;
    private final AdminCatalog admin;
    private final PgExtensionCatalog store;
    private final AdminCatalogMapper mapper;
    private final ObjectMapper json;

    public AdminSkillController(AdminCatalog admin, PgExtensionCatalog store, AdminCatalogMapper mapper, ObjectMapper json) {
        this.admin = admin;
        this.store = store;
        this.mapper = mapper;
        this.json = json;
    }

    @GetMapping
    public List<Entry> list() {
        return admin.entries(SKILL);
    }

    @GetMapping("/{id}")
    public Entry get(@PathVariable String id) {
        return admin.entry(SKILL, id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Entry create(@RequestBody Create input, HttpServletRequest request) {
        return admin.create(SKILL, new NewDraft(input.id(), input.name(), null, null, draftJson(input.draft()),
                requireIdentity(request).actor().rlzyId()));
    }

    @PutMapping("/{id}/draft")
    public Entry save(@PathVariable String id, @RequestBody Edit input, HttpServletRequest request) {
        return admin.save(SKILL, new DraftEdit(id, draftJson(input.draft()), input.expectedUpdatedAt(),
                requireIdentity(request).actor().rlzyId()));
    }

    @PostMapping("/{id}/publish")
    public Entry publish(@PathVariable String id, @RequestBody AdminCatalog.Publish input, HttpServletRequest request) {
        return admin.publish(SKILL, id, input, requireIdentity(request).actor().rlzyId(), source -> {
            var draft = json.convertValue(source.entry().draft(), Draft.class);
            var skill = new SkillDef(id, source.entry().name(), draft.description(), draft.markdownBody(), draft.activationMode());
            return store.publishSkill(skill, source.publication());
        });
    }

    @PostMapping("/{id}/toggle")
    public Entry toggle(@PathVariable String id, @RequestBody AdminCatalog.Toggle input, HttpServletRequest request) {
        SpiChecks.require(input.enabled() != null, "enabled");
        String rlzyId = requireIdentity(request).actor().rlzyId();
        var change = new AdminCatalog.Change(id, input.expectedUpdatedAt(), rlzyId, "TOGGLE",
                JsonNodeFactory.instance.objectNode().put("enabled", input.enabled()));
        return admin.change(SKILL, change, () -> mapper.setSkillEnabled(id, input.enabled(), rlzyId));
    }

    @PostMapping("/{id}/rollback")
    public Entry rollback(@PathVariable String id, @RequestBody AdminCatalog.Rollback input, HttpServletRequest request) {
        String rlzyId = requireIdentity(request).actor().rlzyId();
        var change = new AdminCatalog.Change(id, input.expectedUpdatedAt(), rlzyId, "ROLLBACK",
                JsonNodeFactory.instance.objectNode().put("revision", input.revision()));
        return admin.change(SKILL, change, () -> {
            revision(id, input.revision());
            store.activateSkill(id, input.revision(), rlzyId);
        });
    }

    @GetMapping("/{id}/revisions")
    public List<RevisionInfo> revisions(@PathVariable String id) {
        return admin.revisions(SKILL, id);
    }

    @GetMapping("/{id}/revisions/{number}")
    public SkillVersion revision(@PathVariable String id, @PathVariable int number) {
        SpiChecks.require(number > 0, "revision");
        return store.skill(id, number).orElseThrow(AdminCatalog::missing);
    }

    @GetMapping("/{id}/diff")
    public AdminCatalog.Diff<SkillVersion> diff(@PathVariable String id, @RequestParam int from, @RequestParam int to) {
        return new AdminCatalog.Diff<>(revision(id, from), revision(id, to));
    }

    private JsonNode draftJson(Draft draft) {
        SpiChecks.require(draft != null && draft.activationMode() != null, "activationMode");
        AdminCatalog.text(draft.description(), MAX_DESCRIPTION, "description");
        AdminCatalog.text(draft.markdownBody(), MAX_MARKDOWN, "markdownBody");
        return json.valueToTree(draft);
    }

    /** 未发布 Skill 的标识、名称和首份正文。 */
    public record Create(String id, String name, Draft draft) {
    }

    /** 管理员最近读取的配置令牌与草稿正文。 */
    public record Edit(Instant expectedUpdatedAt, Draft draft) {
    }

    /** Skill 版本化正文和激活策略。 */
    public record Draft(String description, String markdownBody, ActivationMode activationMode) {
    }
}
