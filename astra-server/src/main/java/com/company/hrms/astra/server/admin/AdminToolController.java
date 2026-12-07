package com.company.hrms.astra.server.admin;

import com.company.hrms.astra.core.ToolGate;
import com.company.hrms.astra.hr.http.DeclarativeHttpToolExecutor;
import com.company.hrms.astra.hr.http.DeclarativeHttpToolExecutor.Trial;
import com.company.hrms.astra.hr.http.HttpToolSpec;
import com.company.hrms.astra.hr.revision.HrExtensionCatalog;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.spi.tool.ToolInvocation;
import com.company.hrms.astra.spi.tool.ToolMeta;
import com.company.hrms.astra.spi.tool.ToolSchema;
import com.company.hrms.astra.store.pg.PgExtensionCatalog;
import com.company.hrms.astra.store.pg.PgExtensionCatalog.ToolVersion;
import com.company.hrms.astra.store.pg.mapper.AdminCatalogMapper.DraftEdit;
import com.company.hrms.astra.store.pg.mapper.AdminCatalogMapper.Entry;
import com.company.hrms.astra.store.pg.mapper.AdminCatalogMapper.NewDraft;
import com.company.hrms.astra.store.pg.mapper.AdminCatalogMapper.RevisionInfo;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;

import static com.company.hrms.astra.server.identity.RlzyIdentityFilter.requireIdentity;
import static com.company.hrms.astra.store.pg.PgExtensionCatalog.ConfigType.TOOL;

/** 管理声明式工具草稿与版本，试调使用生产执行器的受控传输与投影。 */
@RestController
@RequestMapping("/api/v1/admin/declarative-tools")
public final class AdminToolController {
    private static final int MAX_DESCRIPTION = 4 * 1024;
    private static final String TARGET_TYPE = "declarative_tool";
    private final AdminCatalog admin;
    private final HrExtensionCatalog catalog;
    private final PgExtensionCatalog store;
    private final ObjectProvider<DeclarativeHttpToolExecutor> executor;
    private final ObjectMapper json;

    public AdminToolController(AdminCatalog admin, HrExtensionCatalog catalog, PgExtensionCatalog store,
                               ObjectProvider<DeclarativeHttpToolExecutor> executor, ObjectMapper json) {
        this.admin = admin;
        this.catalog = catalog;
        this.store = store;
        this.executor = executor;
        this.json = json;
    }

    @GetMapping
    public List<Entry> list() {
        return admin.entries(TOOL);
    }

    @GetMapping("/{id}")
    public Entry get(@PathVariable String id) {
        return admin.entry(TOOL, id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Entry create(@RequestBody Create input, HttpServletRequest request) {
        return admin.create(TOOL, new NewDraft(input.id(), input.name(), null, null, draftJson(input.id(), input.draft()),
                requireIdentity(request).actor().rlzyId()));
    }

    @PutMapping("/{id}/draft")
    public Entry save(@PathVariable String id, @RequestBody Edit input, HttpServletRequest request) {
        return admin.save(TOOL, new DraftEdit(id, draftJson(id, input.draft()), input.expectedUpdatedAt(),
                requireIdentity(request).actor().rlzyId()));
    }

    @PostMapping("/{id}/publish")
    public Entry publish(@PathVariable String id, @RequestBody AdminCatalog.Publish input, HttpServletRequest request) {
        return admin.publish(TOOL, id, input, requireIdentity(request).actor().rlzyId(), source -> {
            var draft = json.convertValue(source.entry().draft(), Draft.class);
            var schema = draft.schema(id);
            ToolGate.validateSchema(schema);
            return catalog.publishHttpTool(source.entry().name(), schema, draft.meta(), draft.http(), source.publication());
        });
    }

    @PostMapping("/{id}/toggle")
    public Entry toggle(@PathVariable String id, @RequestBody AdminCatalog.Toggle input, HttpServletRequest request) {
        SpiChecks.require(input.enabled() != null, "enabled");
        String rlzyId = requireIdentity(request).actor().rlzyId();
        var change = new AdminCatalog.Change(id, input.expectedUpdatedAt(), rlzyId, "TOGGLE",
                JsonNodeFactory.instance.objectNode().put("enabled", input.enabled()));
        return admin.change(TOOL, change, () -> catalog.setHttpToolEnabled(id, input.enabled(), rlzyId));
    }

    @PostMapping("/{id}/rollback")
    public Entry rollback(@PathVariable String id, @RequestBody AdminCatalog.Rollback input, HttpServletRequest request) {
        String rlzyId = requireIdentity(request).actor().rlzyId();
        var change = new AdminCatalog.Change(id, input.expectedUpdatedAt(), rlzyId, "ROLLBACK",
                JsonNodeFactory.instance.objectNode().put("revision", input.revision()));
        return admin.change(TOOL, change, () -> {
            var version = revision(id, input.revision());
            var draft = fromVersion(version);
            var schema = draft.schema(id);
            ToolGate.validateSchema(schema);
            executor().bind(schema, draft.meta(), draft.http());
            catalog.activateHttpTool(id, input.revision(), rlzyId);
        });
    }

    @GetMapping("/{id}/revisions")
    public List<RevisionInfo> revisions(@PathVariable String id) {
        return admin.revisions(TOOL, id);
    }

    @GetMapping("/{id}/revisions/{number}")
    public ToolVersion revision(@PathVariable String id, @PathVariable int number) {
        SpiChecks.require(number > 0, "revision");
        return store.tool(id, number).orElseThrow(AdminCatalog::missing);
    }

    @GetMapping("/{id}/diff")
    public AdminCatalog.Diff<ToolVersion> diff(@PathVariable String id, @RequestParam int from, @RequestParam int to) {
        return new AdminCatalog.Diff<>(revision(id, from), revision(id, to));
    }

    @PostMapping("/{id}/test")
    public Trial test(@PathVariable String id, @RequestBody Sample input, HttpServletRequest request) {
        var actor = requireIdentity(request).actor();
        var row = admin.entry(TOOL, id);
        AdminCatalog.verifyVersion(row, input.expectedUpdatedAt());
        SpiChecks.require(row.draft() != null, "draft");
        var draft = json.convertValue(row.draft(), Draft.class);
        Trial trial;
        try {
            var definition = executor().bind(draft.schema(id), draft.meta(), draft.http());
            var sample = new ToolInvocation("admin-test", actor, "admin-test", input.arguments(), null);
            trial = executor().test(definition, draft.http(), sample);
        } catch (AstraException rejected) {
            auditTrial(actor.rlzyId(), id, rejected.code().name());
            throw rejected;
        }
        auditTrial(actor.rlzyId(), id, trial.mode());
        return trial;
    }

    private void auditTrial(String rlzyId, String id, String result) {
        store.inTransaction(() -> {
            admin.record(rlzyId, "TEST", TARGET_TYPE, id, JsonNodeFactory.instance.objectNode().put("result", result));
            return null;
        });
    }

    private JsonNode draftJson(String id, Draft draft) {
        SpiChecks.require(draft != null, "draft");
        var schema = draft.schema(id);
        ToolGate.validateSchema(schema);
        executor().bind(schema, draft.meta(), draft.http());
        return json.valueToTree(draft);
    }

    private Draft fromVersion(ToolVersion version) {
        return new Draft(version.description(), version.inputSchema(),
                json.convertValue(version.metaSpec(), ToolMeta.class), json.convertValue(version.httpSpec(), HttpToolSpec.class));
    }

    private DeclarativeHttpToolExecutor executor() {
        var configured = executor.getIfAvailable();
        if (configured == null) {
            throw new AstraException(ErrorCode.E_SEAM_MISSING, "未配置声明式工具的 HRMS 数据源");
        }
        return configured;
    }

    /** 新工具标识、显示名和首份草稿。 */
    public record Create(String id, String name, Draft draft) {
    }

    /** 草稿与读取时的令牌。 */
    public record Edit(Instant expectedUpdatedAt, Draft draft) {
    }

    /** 工具 Schema、风险元数据与受控 HTTP 模板。 */
    public record Draft(String description, JsonNode inputSchema, ToolMeta meta, HttpToolSpec http) {
        ToolSchema schema(String id) {
            AdminCatalog.text(description, MAX_DESCRIPTION, "description");
            SpiChecks.require(meta != null && http != null, "tool");
            return new ToolSchema(id, description, inputSchema);
        }
    }

    /** 只接受已保存草稿的令牌与测试入参。 */
    public record Sample(Instant expectedUpdatedAt, JsonNode arguments) {
    }
}
