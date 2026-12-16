package com.company.hrms.astra.server.admin;

import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.store.db.DbExtensionCatalog;
import com.company.hrms.astra.store.db.DbMcpCatalog;
import com.company.hrms.astra.store.db.approval.DbApprovalStore;
import com.company.hrms.astra.store.db.mapper.McpMapper;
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

    @GetMapping("/tools")
    public List<DbMcpCatalog.Entry> tools() {
        return catalog.tools();
    }

    @PutMapping("/tools/{toolName}/exposure")
    public DbMcpCatalog.Entry change(@PathVariable String toolName, @RequestBody Toggle toggle, HttpServletRequest request) {
        SpiChecks.require(toggle.enabled() != null, "enabled");
        var change = new McpMapper.Exposure(toolName, toggle.enabled(), requireIdentity(request).actor().rlzyId());
        return store.inApprovalConfigurationTransaction(() -> {
            var tool = find(toolName);
            SpiChecks.require(!change.enabled() || tool.enabled(), "tool.enabled");
            if (mapper.updateExposure(change) == 0) {
                mapper.insertExposure(change);
            }
            // 锁内检查变更后的全局覆盖，防止与另一个副本删除审批规则交错提交。
            if (change.enabled()) {
                approvals.verifyConfiguration();
            }
            admin.record(change.rlzyId(), "TOGGLE", "mcp_tool", toolName,
                    JsonNodeFactory.instance.objectNode().put("enabled", change.enabled()));
            return find(toolName);
        });
    }

    private DbMcpCatalog.Entry find(String name) {
        return tools().stream().filter(tool -> tool.toolName().equals(name)).findFirst().orElseThrow(AdminCatalog::missing);
    }

    @GetMapping("/audits")
    public List<McpMapper.Audit> audits(@RequestParam(name = "rlzy_id", required = false) String rlzyId,
                                        @RequestParam(required = false) String toolName,
                                        @RequestParam(required = false) McpMapper.Outcome outcome,
                                        @RequestParam(defaultValue = "1") int page,
                                        @RequestParam(defaultValue = "20") int size) {
        SpiChecks.require(page > 0 && size > 0 && size <= MAX_PAGE_SIZE, "page");
        var filter = new McpMapper.Filter(optional(rlzyId), optional(toolName), outcome);
        return mapper.audits(filter, size, (page - 1L) * size);
    }

    private static String optional(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    /** 目标值必须显式传入，客户端重试不会反转开关。 */
    public record Toggle(Boolean enabled) {}
}
