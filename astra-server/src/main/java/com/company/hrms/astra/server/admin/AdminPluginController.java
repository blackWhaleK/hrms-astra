package com.company.hrms.astra.server.admin;

import com.company.hrms.astra.hr.revision.HrExtensionCatalog;
import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.spi.plugin.PluginDefinition;
import com.company.hrms.astra.spi.tool.ToolMeta;
import com.company.hrms.astra.spi.tool.ToolSchema;
import com.company.hrms.astra.store.pg.PgExtensionCatalog;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static com.company.hrms.astra.server.identity.RlzyIdentityFilter.requireIdentity;

/** 列出当前部署的代码插件，开关与审批配置及审计共享事务。 */
@RestController
@RequestMapping("/api/v1/admin/plugins")
public final class AdminPluginController {
    private final HrExtensionCatalog catalog;
    private final PgExtensionCatalog store;
    private final AdminCatalog admin;

    public AdminPluginController(HrExtensionCatalog catalog, PgExtensionCatalog store, AdminCatalog admin) {
        this.catalog = catalog;
        this.store = store;
        this.admin = admin;
    }

    @GetMapping
    public List<Plugin> list() {
        return catalog.plugins().stream().map(this::view).toList();
    }

    @PostMapping("/{id}/toggle")
    public Plugin toggle(@PathVariable String id, @RequestBody Toggle input, HttpServletRequest request) {
        SpiChecks.require(input.enabled() != null, "enabled");
        String rlzyId = requireIdentity(request).actor().rlzyId();
        return store.inApprovalConfigurationTransaction(() -> {
            var definition = catalog.plugins().stream().filter(plugin -> plugin.pluginId().equals(id)).findFirst()
                    .orElseThrow(AdminCatalog::missing);
            catalog.setPluginEnabled(id, input.enabled(), rlzyId);
            admin.record(rlzyId, "TOGGLE", "plugin", id, JsonNodeFactory.instance.objectNode().put("enabled", input.enabled()));
            return view(definition);
        });
    }

    private Plugin view(PluginDefinition plugin) {
        var tools = plugin.tools().stream().map(tool -> new Tool(tool.schema(), tool.meta())).toList();
        return new Plugin(plugin.pluginId(), plugin.name(), plugin.description(), plugin.version(),
                store.pluginEnabled(plugin.pluginId()), tools);
    }

    /** 代码插件的目录视图和当前开关。 */
    public record Plugin(String pluginId, String name, String description, String version, boolean enabled, List<Tool> tools) {
    }

    /** 工具声明的公开 Schema 和安全元数据。 */
    public record Tool(ToolSchema schema, ToolMeta meta) {
    }

    /** 明确目标开关状态，重复提交不会反转结果。 */
    public record Toggle(Boolean enabled) {
    }
}
