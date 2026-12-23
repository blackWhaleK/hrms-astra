package com.company.hrms.astra.store.db;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.protocol.JcsCanonicalizer;
import com.company.hrms.astra.protocol.Sha256;
import com.company.hrms.astra.spi.tool.ToolMeta;
import com.company.hrms.astra.store.db.mapper.ApprovalMapper;
import com.company.hrms.astra.store.db.mapper.ExtensionCatalogMapper;
import com.company.hrms.astra.store.db.mapper.McpMapper;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 可跨线程共享的场景目录。按请求读取生效快照，不缓存暴露、启停或审批资格。 */
public final class DbMcpCatalog {
    public static final String MCP_ID = "astra.mcp";
    private static final String DECLARATIVE = "DECLARATIVE";
    private static final JsonMapper JSON = new JsonMapper();
    private final McpMapper mapper;
    private final ExtensionCatalogMapper extensions;
    private final ApprovalMapper approvals;
    private final String endpoint;

    DbMcpCatalog(McpMapper mapper, ExtensionCatalogMapper extensions, ApprovalMapper approvals, String endpoint) {
        this.mapper = mapper;
        this.extensions = extensions;
        this.approvals = approvals;
        this.endpoint = requireEndpoint(endpoint);
    }

    /** 即使关闭 MCP 路由，管理目录仍会展示端点，两处必须使用同一固定路径规则。 */
    public static String requireEndpoint(String endpoint) {
        if (endpoint == null || !endpoint.matches("(/[a-zA-Z0-9_-]+)+") || endpoint.startsWith("/api/")) {
            throw new IllegalArgumentException("MCP 端点必须为独立固定路径");
        }
        return endpoint;
    }

    public List<Scene> scenes() {
        return mapper.scenes(null).stream().map(this::scene).toList();
    }

    public Optional<Scene> find(String agentId) {
        return mapper.scenes(agentId).stream().findFirst().map(this::scene);
    }

    private Scene scene(McpMapper.SceneRow row) {
        var tools = row.activeRevision() > 0 ? entries(row) : List.<Entry>of();
        return new Scene(row.agentId(), row.name(), row.description() == null ? "" : row.description(),
                row.allowedRoles(), row.activeRevision(), row.enabled(), row.exposed(),
                tools.stream().allMatch(Entry::covered), endpoint + "/" + row.agentId(), tools);
    }

    private List<Entry> entries(McpMapper.SceneRow row) {
        // 先校验整组快照，防止把其他场景的合法工具单独拼进当前版本。
        var snapshots = row.snapshots();
        if (snapshots == null || !snapshots.isArray()
                || !Sha256.hex(JcsCanonicalizer.canonicalize(snapshots)).equals(row.fingerprint())) {
            throw new AstraException(ErrorCode.E_LEDGER_INTEGRITY, "场景工具集摘要不一致");
        }
        var tools = new ArrayList<Entry>();
        // 同一插件在本次目录读取中共用开关，不能据此放宽 Web 冻结绑定的审批要求。
        var plugins = new HashMap<String, Boolean>();
        for (var snapshot : snapshots) {
            String name = snapshot.path("name").asText();
            String source = snapshot.path("source").asText();
            var meta = metadata(snapshot);
            // 本人提问虽然是只读元数据，仍需要有状态的工作台，不能作为普通只读调用执行。
            boolean covered = meta.effectKind() == ToolMeta.EffectKind.NONE
                    || meta.outward() && approvals.hasAgentFallback(row.agentId(), name);
            boolean enabled = DECLARATIVE.equals(source) ? mapper.declarativeEnabled(name)
                    : plugins.computeIfAbsent(source, this::pluginEnabled);
            tools.add(new Entry(name, source, snapshot.path("rev").asText(), meta, enabled, covered, snapshot));
        }
        return List.copyOf(tools);
    }

    private static ToolMeta metadata(JsonNode snapshot) {
        try {
            return JSON.convertValue(snapshot.path("meta"), ToolMeta.class);
        } catch (IllegalArgumentException cause) {
            throw new AstraException(ErrorCode.E_LEDGER_INTEGRITY, "场景工具策略无效", Map.of(), cause);
        }
    }

    private boolean pluginEnabled(String source) {
        return !Boolean.FALSE.equals(extensions.pluginEnabled(source));
    }

    /** 场景准入与各工具的独立角色要求必须同时满足。 */
    public record Scene(String agentId, String name, String description, List<String> allowedRoles, int activeRevision,
                        boolean enabled, boolean exposed, boolean covered, String endpointPath, List<Entry> tools) {
        @JsonProperty("blockedTools")
        public List<String> blockedTools() {
            return tools.stream().filter(tool -> !tool.stateless()).map(Entry::toolName).toList();
        }

        public boolean visible(List<String> roles) {
            return exposed && enabled && activeRevision > 0 && roles.stream().anyMatch(allowedRoles::contains);
        }
    }

    /** 仅运行时使用完整快照，管理接口只序列化摘要。 */
    public record Entry(String toolName, String source, String revision, ToolMeta meta,
                        boolean enabled, boolean covered, @JsonIgnore JsonNode snapshot) {
        public boolean stateless() {
            return switch (meta.effectKind()) {
                case NONE, OUTWARD -> true;
                case LOCAL, INTERACTIVE -> false;
            };
        }

        public boolean visible(List<String> roles) {
            var required = meta.requiredRoles();
            return stateless() && enabled && covered && (required.isEmpty() || required.stream().anyMatch(roles::contains));
        }
    }
}
