package com.company.hrms.astra.hr.revision;

import com.company.hrms.astra.core.AgentRevision;
import com.company.hrms.astra.hr.http.DeclarativeHttpToolExecutor;
import com.company.hrms.astra.hr.http.HttpToolSpec;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.protocol.JcsCanonicalizer;
import com.company.hrms.astra.protocol.Sha256;
import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.spi.hrms.HrmsGateway.WriteOperation;
import com.company.hrms.astra.spi.plugin.AstraPlugin;
import com.company.hrms.astra.spi.plugin.PluginDefinition;
import com.company.hrms.astra.spi.prompt.PromptSection;
import com.company.hrms.astra.spi.tool.ToolDef;
import com.company.hrms.astra.spi.tool.ToolMeta;
import com.company.hrms.astra.spi.tool.ToolSchema;
import com.company.hrms.astra.store.db.DbExtensionCatalog;
import com.company.hrms.astra.store.db.DbExtensionCatalog.Publication;
import com.company.hrms.astra.store.db.DbExtensionCatalog.ToolSpec;
import com.company.hrms.astra.store.db.DbExtensionCatalog.ToolVersion;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

final class RevisionTools {
    private static final String DECLARATIVE = "DECLARATIVE";
    private static final JsonMapper JSON = new JsonMapper();
    private static final Map<String, WriteOperation> STANDARD_WRITES = Arrays.stream(WriteOperation.values())
            .collect(Collectors.toUnmodifiableMap(WriteOperation::toolName, Function.identity()));

    private final DbExtensionCatalog store;
    private final DeclarativeHttpToolExecutor executor;
    private final Map<String, Binding> code = new LinkedHashMap<>();
    private final Map<String, PluginDefinition> plugins = new LinkedHashMap<>();

    RevisionTools(DbExtensionCatalog store, List<AstraPlugin> registrations, DeclarativeHttpToolExecutor executor) {
        this.store = store;
        this.executor = executor;
        for (AstraPlugin registration : registrations) {
            var plugin = PluginDefinition.from(registration);
            SpiChecks.require(plugins.putIfAbsent(plugin.pluginId(), plugin) == null, "plugin.id");
            for (ToolDef tool : plugin.tools()) {
                SpiChecks.require(!tool.name().startsWith("ext_hr_"), "plugin.toolName");
                var binding = new Binding(tool, plugin.pluginId(), plugin.version(),
                        hash(toolPolicy(tool.schema(), JSON.valueToTree(tool.meta()))));
                SpiChecks.require(code.putIfAbsent(tool.name(), binding) == null, "plugins.toolName");
            }
        }
    }

    List<PluginDefinition> plugins() {
        return List.copyOf(plugins.values());
    }

    int publishHttpTool(String displayName, ToolSchema schema, ToolMeta meta, HttpToolSpec http, Publication publication) {
        requireExecutor().bind(schema, meta, http);
        JsonNode metaSpec = JSON.valueToTree(meta);
        JsonNode httpSpec = JSON.valueToTree(http);
        String policyHash = hash(toolPolicy(schema, metaSpec).set("httpSpec", httpSpec));
        return store.publishTool(new ToolSpec(schema.name(), displayName, schema.description(), schema.inputSchema(),
                metaSpec, httpSpec, policyHash), publication);
    }

    Optional<Binding> current(String name) {
        var plugin = code.get(name);
        if (plugin != null) {
            return store.pluginEnabled(plugin.source()) ? Optional.of(plugin) : Optional.empty();
        }
        var version = store.activeTool(name).orElseThrow(RevisionTools::missing);
        return Optional.of(bind(version));
    }

    Binding pinned(JsonNode snapshot) {
        String name = snapshot.path("name").asText();
        String source = snapshot.path("source").asText();
        var revision = snapshot.path("rev");
        Binding binding;
        if (DECLARATIVE.equals(source)) {
            var version = store.tool(name, revision.asInt()).orElseThrow(RevisionTools::missing);
            binding = bind(version);
        } else {
            binding = code.get(name);
            if (binding == null || !binding.source().equals(source) || !binding.revision().equals(revision.asText())) {
                throw missing();
            }
        }
        var expected = binding.snapshot();
        // 旧版代码工具按原始元数据计算摘要。仅在可无损推导分级时复原当时的字节形状。
        var meta = binding.definition().meta();
        if (!snapshot.path("meta").has("effectKind")
                && (meta.effectKind() == ToolMeta.EffectKind.NONE || meta.outward())) {
            var legacy = (ObjectNode) expected.get("meta");
            legacy.remove("effectKind");
            if (!DECLARATIVE.equals(source)) {
                expected.put("policyHash", hash(toolPolicy(binding.definition().schema(), legacy)));
            }
        }
        if (!expected.equals(snapshot)) {
            throw integrity("Agent 工具快照与锁定来源不一致");
        }
        return binding;
    }

    List<PromptSection> sections(List<Binding> bindings) {
        var sources = new LinkedHashSet<String>();
        var sections = new ArrayList<PromptSection>();
        for (var binding : bindings) {
            if (!DECLARATIVE.equals(binding.source()) && sources.add(binding.source())) {
                var plugin = plugins.get(binding.source());
                for (var section : plugin.promptSections()) {
                    sections.add(new PromptSection(PromptSection.Layer.BUNDLE_SKILLS,
                            plugin.pluginId() + ":" + section.name(), plugin.version(), section.text()));
                }
            }
        }
        return List.copyOf(sections);
    }

    private Binding bind(ToolVersion version) {
        var schema = new ToolSchema(version.toolName(), version.description(), version.inputSchema());
        String expected = hash(toolPolicy(schema, version.metaSpec()).set("httpSpec", version.httpSpec()));
        if (!expected.equals(version.policyHash())) {
            throw integrity("声明式工具策略摘要不一致");
        }
        try {
            var meta = JSON.treeToValue(version.metaSpec(), ToolMeta.class);
            var http = JSON.treeToValue(version.httpSpec(), HttpToolSpec.class);
            return new Binding(requireExecutor().bind(schema, meta, http), DECLARATIVE,
                    Integer.toString(version.revision()), expected);
        } catch (JsonProcessingException cause) {
            throw new AstraException(ErrorCode.E_LEDGER_INTEGRITY, "无法重建声明式工具修订", Map.of(), cause);
        }
    }

    private DeclarativeHttpToolExecutor requireExecutor() {
        if (executor == null) {
            throw new AstraException(ErrorCode.E_SEAM_MISSING, "未配置声明式工具的 HRMS 数据源");
        }
        return executor;
    }

    private static ObjectNode toolPolicy(ToolSchema schema, JsonNode metadata) {
        var data = JSON.createObjectNode().put("name", schema.name()).put("description", schema.description());
        data.set("schema", schema.inputSchema());
        data.set("meta", metadata);
        return data;
    }

    static String hash(JsonNode data) {
        return Sha256.hex(JcsCanonicalizer.canonicalize(data));
    }

    static AstraException missing() {
        return new AstraException(ErrorCode.E_SEAM_MISSING, "锁定的扩展修订或执行绑定不存在");
    }

    static AstraException integrity(String message) {
        return new AstraException(ErrorCode.E_LEDGER_INTEGRITY, message);
    }

    record Binding(ToolDef definition, String source, String revision, String policyHash) {
        AgentRevision.Tool runtimeTool() {
            var operation = !definition.meta().outward() || DECLARATIVE.equals(source)
                    ? null : STANDARD_WRITES.get(definition.name());
            return new AgentRevision.Tool(definition, operation);
        }

        ObjectNode snapshot() {
            var node = toolPolicy(definition.schema(), JSON.valueToTree(definition.meta()))
                    .put("source", source).put("policyHash", policyHash)
                    .put("deferLoading", definition.meta().deferLoading().name());
            if (DECLARATIVE.equals(source)) {
                node.put("rev", Integer.parseInt(revision));
            } else {
                node.put("rev", revision);
            }
            return node;
        }
    }
}
