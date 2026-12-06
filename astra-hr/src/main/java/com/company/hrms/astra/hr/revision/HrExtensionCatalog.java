package com.company.hrms.astra.hr.revision;

import com.company.hrms.astra.core.AgentRevision;
import com.company.hrms.astra.core.AgentRevisionSource;
import com.company.hrms.astra.hr.http.DeclarativeHttpToolExecutor;
import com.company.hrms.astra.hr.http.HttpToolSpec;
import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.spi.plugin.AstraPlugin;
import com.company.hrms.astra.spi.prompt.PromptSection;
import com.company.hrms.astra.spi.tool.ToolMeta;
import com.company.hrms.astra.spi.tool.ToolSchema;
import com.company.hrms.astra.store.pg.PgExtensionCatalog;
import com.company.hrms.astra.store.pg.PgExtensionCatalog.AgentHeader;
import com.company.hrms.astra.store.pg.PgExtensionCatalog.AgentSpec;
import com.company.hrms.astra.store.pg.PgExtensionCatalog.AgentVersion;
import com.company.hrms.astra.store.pg.PgExtensionCatalog.ModelSettings;
import com.company.hrms.astra.store.pg.PgExtensionCatalog.Publication;
import com.company.hrms.astra.store.pg.PgExtensionCatalog.SkillVersion;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import static com.company.hrms.astra.hr.revision.RevisionTools.hash;
import static com.company.hrms.astra.hr.revision.RevisionTools.integrity;
import static com.company.hrms.astra.hr.revision.RevisionTools.missing;

/** 冻结和重建 PG Agent 修订。可共享，执行绑定永远使用快照指定的版本。 */
public final class HrExtensionCatalog implements AgentRevisionSource {
    private static final JsonMapper JSON = new JsonMapper();

    private final PgExtensionCatalog store;
    private final RevisionTools tools;

    public HrExtensionCatalog(PgExtensionCatalog store, List<AstraPlugin> plugins, DeclarativeHttpToolExecutor executor) {
        this.store = Objects.requireNonNull(store);
        this.tools = new RevisionTools(store, plugins, executor);
    }

    public List<AgentHeader> availableAgents(Actor actor) {
        return store.enabledAgents().stream().filter(agent -> actor.roles().stream().anyMatch(agent.allowedRoles()::contains))
                .toList();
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
        return store.inApprovalConfigurationTransaction(() -> store.publishAgent(draft.agent(), freeze(draft), publication));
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

    void initializeDefaults(List<AgentDraft> drafts, Publication publication, Map<String, List<String>> previousRoles) {
        store.inApprovalConfigurationTransaction(() -> {
            for (var plugin : tools.plugins()) {
                for (var skill : plugin.builtInSkills()) {
                    store.initializeSkill(skill.definition(), publication);
                }
            }
            for (var draft : drafts) {
                if (store.agent(draft.agent().agentId(), 1).isEmpty()) {
                    store.initializeAgent(draft.agent(), freeze(draft), publication);
                } else if (previousRoles.containsKey(draft.agent().agentId())) {
                    store.refreshInitialAllowedRoles(draft.agent(), previousRoles.get(draft.agent().agentId()), publication);
                }
            }
            return null;
        });
    }

    @Override
    public Optional<AgentRevision> activeRevision(String agentId) {
        return store.activeAgent(agentId).map(this::load);
    }

    @Override
    public Optional<AgentRevision> findRevision(AgentRevision.Key key) {
        return store.agent(key.agentId(), key.revision()).map(this::load);
    }

    private AgentSpec freeze(AgentDraft draft) {
        var bindings = new ArrayList<RevisionTools.Binding>();
        for (String name : draft.tools()) {
            tools.current(name).ifPresent(bindings::add);
        }
        var toolSnapshots = JSON.createArrayNode();
        bindings.forEach(binding -> toolSnapshots.add(binding.snapshot()));
        var boundSkills = JSON.createArrayNode();
        for (String id : draft.skills()) {
            boundSkills.add(skillBinding(store.activeSkill(id).orElseThrow(RevisionTools::missing)));
        }
        return new AgentSpec(draft.model(), draft.persona(), promptHash(draft.persona(), tools.sections(bindings), boundSkills),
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
        if (!promptHash(spec.persona(), sections, spec.boundSkills()).equals(spec.promptHash())) {
            throw integrity("Agent 静态提示词摘要不一致");
        }
        var model = spec.model();
        return new AgentRevision(new AgentRevision.Key(version.agentId(), version.revision()),
                new AgentRevision.Model(model.primaryModel(), model.streaming(), model.maxSteps()), spec.persona(),
                new AgentRevision.Catalog(bindings.stream().map(RevisionTools.Binding::runtimeTool).toList(), sections, skills));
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
