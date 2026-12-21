package com.company.hrms.astra.hr.revision;

import com.company.hrms.astra.core.AgentRevision;
import com.company.hrms.astra.core.AgentRevisionSource;
import com.company.hrms.astra.core.PromptComposer;
import com.company.hrms.astra.hr.http.DeclarativeHttpToolExecutor;
import com.company.hrms.astra.hr.http.HttpToolSpec;
import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.protocol.Sha256;
import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.spi.plugin.AstraPlugin;
import com.company.hrms.astra.spi.plugin.PluginDefinition;
import com.company.hrms.astra.spi.prompt.PromptSection;
import com.company.hrms.astra.spi.tool.ToolMeta;
import com.company.hrms.astra.spi.tool.ToolSchema;
import com.company.hrms.astra.store.db.DbExtensionCatalog;
import com.company.hrms.astra.store.db.DbExtensionCatalog.AgentHeader;
import com.company.hrms.astra.store.db.DbExtensionCatalog.AgentSpec;
import com.company.hrms.astra.store.db.DbExtensionCatalog.AgentVersion;
import com.company.hrms.astra.store.db.DbExtensionCatalog.ModelSettings;
import com.company.hrms.astra.store.db.DbExtensionCatalog.Publication;
import com.company.hrms.astra.store.db.DbExtensionCatalog.SkillVersion;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import static com.company.hrms.astra.hr.revision.RevisionTools.hash;
import static com.company.hrms.astra.hr.revision.RevisionTools.integrity;
import static com.company.hrms.astra.hr.revision.RevisionTools.missing;

/** 冻结和重建 GaussDB Agent 修订。可共享，执行绑定永远使用快照指定的版本。 */
public final class HrExtensionCatalog implements AgentRevisionSource {
    private static final JsonMapper JSON = new JsonMapper();
    private static final Publication STANDARD_WRITE_UPGRADE = new Publication("system", "启用预置 HR 写工具与审批");

    private final DbExtensionCatalog store;
    private final RevisionTools tools;

    public HrExtensionCatalog(DbExtensionCatalog store, List<AstraPlugin> plugins, DeclarativeHttpToolExecutor executor) {
        this.store = Objects.requireNonNull(store);
        this.tools = new RevisionTools(store, plugins, executor);
    }

    public List<AgentHeader> availableAgents(Actor actor) {
        return store.enabledAgents().stream().filter(agent -> actor.roles().stream().anyMatch(agent.allowedRoles()::contains))
                .toList();
    }

    /** 仅返回仍在生效的精确修订，避免目录读取与热发布交错导致策略和执行体错配。 */
    public AgentRevision.Tool currentTool(String name, String revision) {
        return currentBinding(name, revision).runtimeTool();
    }

    private RevisionTools.Binding currentBinding(String name, String revision) {
        return tools.current(name).filter(binding -> binding.revision().equals(revision))
                .orElseThrow(RevisionTools::missing);
    }

    /** 单工具内部修订随会话首事件冻结，包含策略摘要和精确插件版本或 HTTP 修订号。 */
    public JsonNode toolSnapshot(String name, String revision) {
        // 预检与建会话之间若发生热发布，禁止将未校验的新版本写入首事件。
        return currentBinding(name, revision).snapshot();
    }

    public AgentRevision.Tool pinnedTool(JsonNode snapshot) {
        return tools.pinned(snapshot).runtimeTool();
    }

    public void setPluginEnabled(String pluginId, boolean enabled, String rlzyId) {
        SpiChecks.require(tools.plugins().stream().anyMatch(plugin -> plugin.pluginId().equals(pluginId)), "pluginId");
        // 状态影响后续 Agent 发布，已锁定的修订只依赖其精确来源版本。
        store.setPluginEnabled(pluginId, enabled, rlzyId);
    }

    public int publishHttpTool(String displayName, ToolSchema schema, ToolMeta meta, HttpToolSpec http, Publication publication) {
        return tools.publishHttpTool(displayName, schema, meta, http, publication);
    }

    public int publishAgent(AgentDraft draft, Publication publication) {
        return store.inApprovalConfigurationTransaction(() -> store.publishAgent(draft.agent(), freeze(draft, List.of()), publication));
    }

    public List<PluginDefinition> plugins() {
        return tools.plugins();
    }

    public int publishManagedAgent(AgentDraft draft, Publication publication) {
        return store.inApprovalConfigurationTransaction(() -> {
            var spec = freeze(draft, List.of(), true);
            return store.publishAgent(draft.agent(), revision -> {
                var version = new AgentVersion(draft.agent().agentId(), revision, spec);
                JsonNode frozen = sectionRows(PromptComposer.staticSections(load(version)));
                return new AgentSpec(spec.model(), spec.persona(), snapshotHash(spec.promptHash(), frozen),
                        spec.boundSkills(), spec.toolSnapshots(), spec.toolsetFingerprint(), frozen);
            }, publication);
        });
    }

    public AgentPreview preview(AgentDraft draft, Actor actor, Clock clock) {
        return store.inApprovalConfigurationTransaction(() -> {
            var spec = freeze(draft, List.of(), true);
            String id = draft.agent().agentId();
            var proposed = new AgentVersion(id, store.nextAgentRevision(id), spec);
            var request = PromptComposer.preview(load(proposed), actor, clock);
            return new AgentPreview(sectionRows(request.promptSections()), spec.toolSnapshots(), request.tools());
        });
    }

    public AgentPreview historicalPreview(AgentVersion version) {
        return new AgentPreview(sectionRows(PromptComposer.staticSections(load(version))), version.spec().toolSnapshots(), List.of());
    }

    /** 分段渲染与完整工具清单，预览另带示例角色首步披露 Schema。 */
    public record AgentPreview(JsonNode promptSections, JsonNode toolSnapshots, List<ToolSchema> disclosedTools) {
    }

    private static JsonNode sectionRows(List<PromptSection> sections) {
        var rows = JSON.createArrayNode();
        for (var section : sections) {
            rows.addObject().put("name", section.layer().sectionName()).put("source", section.source())
                    .put("layer", section.layer().name()).put("revision", section.revision())
                    .put("text", section.text()).put("sha256", sectionHash(section.text()));
        }
        return rows;
    }

    private static List<PromptSection> readSections(JsonNode rows) {
        if (rows == null) {
            return List.of();
        }
        var sections = new ArrayList<PromptSection>();
        for (var row : rows) {
            try {
                var section = new PromptSection(PromptSection.Layer.valueOf(row.path("layer").asText()),
                        row.path("source").textValue(), row.path("revision").textValue(), row.path("text").textValue());
                if (section.layer() == PromptSection.Layer.RUNTIME_CONTEXT
                        || !sectionHash(section.text()).equals(row.path("sha256").textValue())) {
                    throw integrity("Agent 静态提示词段摘要不一致");
                }
                sections.add(section);
            } catch (IllegalArgumentException cause) {
                throw new AstraException(ErrorCode.E_LEDGER_INTEGRITY, "Agent 静态分段无效", Map.of(), cause);
            }
        }
        return List.copyOf(sections);
    }

    // 新修订将静态分段（含顺序、来源和修订）纳入版本摘要，旧修订沿用原摘要。
    private static String snapshotHash(String bindingHash, JsonNode frozen) {
        if (frozen == null) {
            return bindingHash;
        }
        return hash(JSON.createObjectNode().put("bindings", bindingHash).set("sections", frozen));
    }

    private static String sectionHash(String text) {
        return Sha256.hex(text.getBytes(StandardCharsets.UTF_8));
    }

    public void activateAgent(String agentId, int revision, String rlzyId) {
        store.activateAgent(agentId, revision, rlzyId);
    }

    public void setAgentEnabled(String agentId, boolean enabled, String rlzyId) {
        store.setAgentEnabled(agentId, enabled, rlzyId);
    }

    public void activateHttpTool(String toolName, int revision, String rlzyId) {
        store.activateTool(toolName, revision, rlzyId);
    }

    public void setHttpToolEnabled(String toolName, boolean enabled, String rlzyId) {
        store.setToolEnabled(toolName, enabled, rlzyId);
    }

    void initializeDefaults(List<AgentDraft> drafts, Publication publication, Map<String, String> previousNames,
                            Map<String, List<String>> previousRoles, Map<String, List<String>> writeTools) {
        store.inApprovalConfigurationTransaction(() -> {
            for (var plugin : tools.plugins()) {
                for (var skill : plugin.builtInSkills()) {
                    store.initializeSkill(skill.definition(), publication);
                }
            }
            for (var draft : drafts) {
                String agentId = draft.agent().agentId();
                var initial = store.agent(agentId, 1);
                var writes = coveredWrites(agentId, writeTools.getOrDefault(agentId, List.of()));
                if (initial.isEmpty()) {
                    store.initializeAgent(draft.agent(), freeze(draft, writes), publication);
                    continue;
                }
                // 显示名独立于修订，即使已发布多个版本也只匹配旧出厂名称。
                if (previousNames.containsKey(agentId)) {
                    store.refreshDefaultName(draft.agent(), previousNames.get(agentId));
                }
                if (previousRoles.containsKey(agentId)) {
                    store.refreshInitialAllowedRoles(draft.agent(), previousRoles.get(agentId), publication);
                }
                upgradeDefault(draft, initial.orElseThrow(), writes, publication);
            }
            return null;
        });
    }

    private List<RevisionTools.Binding> coveredWrites(String agentId, List<String> names) {
        var writes = new ArrayList<RevisionTools.Binding>();
        for (String name : names) {
            var binding = tools.current(name);
            if (binding.isEmpty() || !store.hasApprovalFallback(agentId, name)) {
                return List.of();
            }
            writes.add(binding.orElseThrow());
        }
        return List.copyOf(writes);
    }

    private void upgradeDefault(AgentDraft draft, AgentVersion initial, List<RevisionTools.Binding> writes,
                                Publication publication) {
        var original = initial.spec();
        if (writes.isEmpty() || !original.persona().equals(draft.persona())
                || !store.initialAgentUnmodified(draft.agent(), publication)) {
            return;
        }

        var preserved = load(initial);
        var names = preserved.catalog().tools().stream().map(tool -> tool.definition().name()).toList();
        if (!names.equals(draft.tools())) {
            return;
        }

        // 只追加新工具。保留原工具、Skill、模型与人设，并为新修订单独计算摘要。
        var bindings = new ArrayList<RevisionTools.Binding>();
        original.toolSnapshots().forEach(snapshot -> bindings.add(tools.pinned(snapshot)));
        bindings.addAll(writes);
        var next = spec(original.model(), original.persona(), bindings, original.boundSkills());
        store.publishAgent(draft.agent(), next, STANDARD_WRITE_UPGRADE);
    }

    @Override
    public Optional<AgentRevision> activeRevision(String agentId) {
        return store.activeAgent(agentId).map(this::load);
    }

    @Override
    public Optional<AgentRevision> findRevision(AgentRevision.Key key) {
        return store.agent(key.agentId(), key.revision()).map(this::load);
    }

    private AgentSpec freeze(AgentDraft draft, List<RevisionTools.Binding> additionalTools) {
        return freeze(draft, additionalTools, false);
    }

    private AgentSpec freeze(AgentDraft draft, List<RevisionTools.Binding> additionalTools, boolean strict) {
        var bindings = new ArrayList<RevisionTools.Binding>();
        for (String name : draft.tools()) {
            var binding = tools.current(name);
            if (strict && binding.isEmpty()) {
                throw RevisionTools.missing();
            }
            binding.ifPresent(bindings::add);
        }
        bindings.addAll(additionalTools);
        var boundSkills = JSON.createArrayNode();
        for (String id : draft.skills()) {
            boundSkills.add(skillBinding(store.activeSkill(id).orElseThrow(RevisionTools::missing)));
        }
        return spec(draft.model(), draft.persona(), bindings, boundSkills);
    }

    private AgentSpec spec(ModelSettings model, String persona, List<RevisionTools.Binding> bindings, JsonNode boundSkills) {
        var toolSnapshots = JSON.createArrayNode();
        bindings.forEach(binding -> toolSnapshots.add(binding.snapshot()));
        return new AgentSpec(model, persona, promptHash(persona, tools.sections(bindings), boundSkills),
                boundSkills, toolSnapshots, hash(toolSnapshots));
    }

    private AgentRevision load(AgentVersion version) {
        var spec = version.spec();
        var snapshots = spec.toolSnapshots();
        if (!hash(snapshots).equals(spec.toolsetFingerprint())) {
            throw integrity("Agent 工具集摘要不一致");
        }
        var bindings = new ArrayList<RevisionTools.Binding>();
        snapshots.forEach(snapshot -> bindings.add(tools.pinned(snapshot)));
        var skills = loadSkills(spec.boundSkills());
        var sections = tools.sections(bindings);
        String bindingHash = promptHash(spec.persona(), sections, spec.boundSkills());
        if (!snapshotHash(bindingHash, spec.staticSections()).equals(spec.promptHash())) {
            throw integrity("Agent 静态提示词摘要不一致");
        }
        var model = spec.model();
        return new AgentRevision(new AgentRevision.Key(version.agentId(), version.revision()),
                new AgentRevision.Model(model.primaryModel(), model.streaming(), model.maxSteps()), spec.persona(),
                new AgentRevision.Catalog(bindings.stream().map(RevisionTools.Binding::runtimeTool).toList(), sections, skills),
                readSections(spec.staticSections()));
    }

    private List<AgentRevision.Skill> loadSkills(JsonNode bindings) {
        var skills = new ArrayList<AgentRevision.Skill>();
        for (JsonNode binding : bindings) {
            var pinned = store.skill(binding.path("skillId").asText(), binding.path("revisionNo").asInt())
                    .orElseThrow(RevisionTools::missing);
            if (!skillBinding(pinned).equals(binding)) {
                throw integrity("Agent Skill 快照与锁定来源不一致");
            }
            skills.add(new AgentRevision.Skill(pinned.definition(), pinned.revision()));
        }
        return List.copyOf(skills);
    }

    private static ObjectNode skillBinding(SkillVersion version) {
        return JSON.createObjectNode().put("skillId", version.skillId()).put("revisionNo", version.revision())
                .put("activationMode", version.activationMode().name()).put("contentSha256", version.contentHash());
    }

    private static String promptHash(String persona, List<PromptSection> sections, JsonNode skills) {
        var prompt = JSON.createObjectNode().put("persona", persona);
        prompt.set("pluginSections", JSON.valueToTree(sections));
        prompt.set("boundSkills", skills);
        return hash(prompt);
    }

    /** 代理发布输入，以工具名和 Skill 标识表达选择，发布时解析并锁定精确修订。 */
    public record AgentDraft(AgentHeader agent, ModelSettings model, String persona, List<String> tools, List<String> skills) {
        public AgentDraft {
            SpiChecks.require(agent != null && model != null, "agent");
            SpiChecks.text(persona, "agent.persona");
            SpiChecks.names(tools, "agent.tools");
            SpiChecks.names(skills, "agent.skills");
            tools = List.copyOf(tools);
            skills = List.copyOf(skills);
        }
    }
}
