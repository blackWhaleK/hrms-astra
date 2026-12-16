package com.company.hrms.astra.store.db;

import com.company.hrms.astra.spi.plugin.AstraPlugin;
import com.company.hrms.astra.spi.tool.ToolMeta;
import com.company.hrms.astra.store.db.mapper.ApprovalMapper;
import com.company.hrms.astra.store.db.mapper.ExtensionCatalogMapper;
import com.company.hrms.astra.store.db.mapper.McpMapper;
import org.springframework.beans.factory.ObjectProvider;

import java.util.ArrayList;
import java.util.List;

/** 共享的只读 MCP 目录。每次读取当前开关和生效版本，不跨请求缓存审批资格。 */
public final class DbMcpCatalog {
    public static final String MCP_ID = "astra.mcp";
    private final McpMapper mapper;
    private final ExtensionCatalogMapper extensions;
    private final ApprovalMapper approvals;
    private final ObjectProvider<AstraPlugin> plugins;

    DbMcpCatalog(McpMapper mapper, ExtensionCatalogMapper extensions, ApprovalMapper approvals,
                 ObjectProvider<AstraPlugin> plugins) {
        this.mapper = mapper;
        this.extensions = extensions;
        this.approvals = approvals;
        this.plugins = plugins;
    }

    public List<Entry> tools() {
        var exposed = mapper.exposedNames();
        var entries = new ArrayList<Entry>();
        for (var plugin : plugins) {
            boolean enabled = !Boolean.FALSE.equals(extensions.pluginEnabled(plugin.pluginId()));
            for (var tool : plugin.tools()) {
                entries.add(new Entry(tool.name(), plugin.pluginId(), plugin.version(), tool.meta(),
                        enabled, exposed.contains(tool.name()), covered(tool.name(), tool.meta())));
            }
        }
        for (var tool : mapper.published()) {
            entries.add(new Entry(tool.name(), "DECLARATIVE", Integer.toString(tool.revision()), tool.meta(),
                    tool.enabled(), exposed.contains(tool.name()), covered(tool.name(), tool.meta())));
        }
        return List.copyOf(entries);
    }

    private boolean covered(String name, ToolMeta meta) {
        // 普通助手专属规则不能覆盖独立 MCP 会话，必须按实际路由身份匹配。
        return meta.readOnly() || (meta.outward() && approvals.hasAgentFallback(MCP_ID, name));
    }

    public List<String> uncoveredWrites() {
        if (mapper.exposedNames().isEmpty()) {
            return List.of();
        }
        var missing = new ArrayList<String>();
        for (var tool : tools()) {
            // 停用只暂停披露，保留授权。重新启用时在同一配置事务内重新检查兜底。
            if (tool.exposed() && tool.enabled() && !tool.meta().readOnly() && !tool.covered()) {
                missing.add(tool.toolName());
            }
        }
        return missing;
    }

    /** 内置与声明式工具共用的不可变安全视图。 */
    public record Entry(String toolName, String source, String revision, ToolMeta meta,
                        boolean enabled, boolean exposed, boolean covered) {
        public boolean available() {
            return enabled && covered;
        }

        public boolean visible(List<String> roles) {
            var required = meta.requiredRoles();
            return exposed && available() && (required.isEmpty() || required.stream().anyMatch(roles::contains));
        }
    }
}
