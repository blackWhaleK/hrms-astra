package com.company.hrms.astra.server.admin;

import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.store.db.DbExtensionCatalog;
import com.company.hrms.astra.store.db.DbMcpCatalog;
import com.company.hrms.astra.store.db.approval.DbApprovalStore;
import com.company.hrms.astra.store.db.mapper.McpMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static com.company.hrms.astra.server.identity.RlzyIdentityFilter.requireIdentity;

/** 由管理路径过滤器限定 ADMIN。无请求状态，配置变更与审计在同一事务提交。 */
@RestController
@RequestMapping("/api/v1/admin/mcp")
public final class AdminMcpController {
    private static final int MAX_PAGE_SIZE = 100;
    private final DbExtensionCatalog store;
    private final DbApprovalStore approvals;
    private final DbMcpCatalog catalog;
    private final McpMapper mapper;
    private final AdminCatalog admin;

    public AdminMcpController(DbExtensionCatalog store, DbApprovalStore approvals, DbMcpCatalog catalog,
                              McpMapper mapper, AdminCatalog admin) {
        this.store = store;
        this.approvals = approvals;
        this.catalog = catalog;
        this.mapper = mapper;
        this.admin = admin;
    }

    @GetMapping("/scenes")
    public List<DbMcpCatalog.Scene> scenes() {
        return catalog.scenes();
    }

    @PutMapping("/scenes/{agentId}/exposure")
    public DbMcpCatalog.Scene change(@PathVariable String agentId, @RequestBody Toggle toggle,
                                     HttpServletRequest request) {
        SpiChecks.require(toggle.enabled() != null && toggle.enabled().isBoolean(), "enabled");
        var change = new McpMapper.Exposure(agentId, toggle.enabled().booleanValue(), requireIdentity(request).actor().rlzyId());
        // 锁内重新读取生效指针和兜底，防止与发布或另一副本撤销规则交错提交。
        var scene = store.inApprovalConfigurationTransaction(() -> apply(change));
        if (change.enabled()) {
            // 锁内拒绝时先提交审计，再用同一份冻结快照反馈错误，避免异常回滚审计。
            approvals.requireStateless(scene);
        }
        return scene;
    }

    private DbMcpCatalog.Scene apply(McpMapper.Exposure change) {
        String agentId = change.agentId();
        var scene = catalog.find(agentId).orElseThrow(AdminCatalog::missing);
        if (change.enabled()) {
            if (!scene.blockedTools().isEmpty()) {
                var detail = JsonNodeFactory.instance.objectNode().put("activeRevision", scene.activeRevision());
                scene.blockedTools().forEach(detail.putArray(DbApprovalStore.BLOCKED_TOOLS)::add);
                admin.record(change.rlzyId(), "REJECT_EXPOSURE", "mcp_scene", agentId, detail);
                return scene;
            }
            SpiChecks.require(scene.enabled() && scene.activeRevision() > 0, "scene.enabled");
            approvals.requireExposureCoverage(scene);
        }
        if (mapper.updateExposure(change) == 0) {
            mapper.insertExposure(change);
        }
        admin.record(change.rlzyId(), "TOGGLE", "mcp_scene", agentId,
                JsonNodeFactory.instance.objectNode().put("enabled", change.enabled()));
        return catalog.find(agentId).orElseThrow(AdminCatalog::missing);
    }

    @GetMapping("/audits")
    public List<McpMapper.Audit> audits(@RequestParam(required = false) String agentId,
                                        @RequestParam(name = "rlzy_id", required = false) String rlzyId,
                                        @RequestParam(required = false) String toolName,
                                        @RequestParam(required = false) McpMapper.Outcome outcome,
                                        @RequestParam(defaultValue = "1") int page,
                                        @RequestParam(defaultValue = "20") int size) {
        SpiChecks.require(page > 0 && size > 0 && size <= MAX_PAGE_SIZE, "page");
        var filter = new McpMapper.Filter(optional(agentId), optional(rlzyId), optional(toolName), outcome);
        return mapper.audits(filter, size, (page - 1L) * size);
    }

    private static String optional(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    /** 目标值必须显式传入，客户端重试不会反转开关。 */
    public record Toggle(JsonNode enabled) {}
}
