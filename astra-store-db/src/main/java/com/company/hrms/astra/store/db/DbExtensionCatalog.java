package com.company.hrms.astra.store.db;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.protocol.JcsCanonicalizer;
import com.company.hrms.astra.protocol.Sha256;
import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.spi.skill.ActivationMode;
import com.company.hrms.astra.spi.skill.SkillDef;
import com.company.hrms.astra.store.db.approval.DbApprovalStore;
import com.company.hrms.astra.store.db.mapper.ExtensionCatalogMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.IntFunction;
import java.util.function.Supplier;

/** 线程安全的 GaussDB 扩展目录。发布事务在所属配置行锁下分配新修订并切换指针。 */
public final class DbExtensionCatalog {
    private static final JsonMapper JSON = new JsonMapper();

    private final ExtensionCatalogMapper mapper;
    private final TransactionTemplate transactions;
    private final DbApprovalStore approvals;

    DbExtensionCatalog(ExtensionCatalogMapper mapper, PlatformTransactionManager manager, DbApprovalStore approvals) {
        this.mapper = mapper;
        this.approvals = approvals;
        transactions = new TransactionTemplate(manager);
    }

    public void setPluginEnabled(String pluginId, boolean enabled, String rlzyId) {
        SpiChecks.text(pluginId, "pluginId");
        SpiChecks.text(rlzyId, "rlzy_id");
        approvals.changeExtension(() -> {
            if (mapper.updatePlugin(pluginId, enabled, rlzyId) == 0) {
                mapper.setPluginEnabled(pluginId, enabled, rlzyId);
            }
            return null;
        });
    }

    public boolean pluginEnabled(String pluginId) {
        return !Boolean.FALSE.equals(mapper.pluginEnabled(pluginId));
    }

    public void initializeSkill(SkillDef skill, Publication publication) {
        approvals.inConfigurationTransaction(() -> {
            if (mapper.ensureSkill(skill, "BUILTIN", publication.rlzyId()) == 1) {
                mapper.insertSkill(skill, 1, contentHash(skill), publication);
            }
            return null;
        });
    }

    public int publishSkill(SkillDef skill, Publication publication) {
        return approvals.inConfigurationTransaction(() -> {
            mapper.ensureSkill(skill, "ADMIN", publication.rlzyId());
            // 名称位于 V1 主表，保持稳定以便旧版 SkillDef 可以精确重建。
            SpiChecks.require(skill.name().equals(mapper.lockSkill(skill.skillId())), "skill.name");
            int revision = mapper.nextSkillRevision(skill.skillId());
            mapper.insertSkill(skill, revision, contentHash(skill), publication);
            requireRevision(mapper.activateSkill(skill.skillId(), revision, publication.rlzyId()));
            return revision;
        });
    }

    public Optional<SkillVersion> activeSkill(String skillId) {
        return verifiedSkill(mapper.activeSkill(skillId));
    }

    public Optional<SkillVersion> skill(String skillId, int revision) {
        return verifiedSkill(mapper.skill(skillId, revision));
    }

    public void activateSkill(String skillId, int revision, String rlzyId) {
        skill(skillId, revision).orElseThrow(DbExtensionCatalog::missing);
        requireRevision(mapper.activateSkill(skillId, revision, rlzyId));
    }

    public int publishTool(ToolSpec tool, Publication publication) {
        return approvals.changeExtension(() -> {
            mapper.ensureTool(tool, publication.rlzyId());
            requireLocked(mapper.lockTool(tool.toolName()));
            int revision = mapper.nextToolRevision(tool.toolName());
            mapper.insertTool(tool, revision, publication);
            requireRevision(mapper.activateTool(tool.toolName(), revision, publication.rlzyId()));
            return revision;
        });
    }

    public Optional<ToolVersion> activeTool(String toolName) {
        return Optional.ofNullable(mapper.activeTool(toolName));
    }

    public Optional<ToolVersion> tool(String toolName, int revision) {
        return Optional.ofNullable(mapper.tool(toolName, revision));
    }

    public void activateTool(String toolName, int revision, String rlzyId) {
        approvals.changeExtension(() -> {
            var target = tool(toolName, revision).orElseThrow(DbExtensionCatalog::missing);
            requireDeclarativePolicy(target.toolName(), target.metaSpec(), target.httpSpec());
            requireRevision(mapper.activateTool(toolName, revision, rlzyId));
            return null;
        });
    }

    public void setToolEnabled(String toolName, boolean enabled, String rlzyId) {
        approvals.changeExtension(() -> {
            requireRevision(mapper.setToolEnabled(toolName, enabled, rlzyId));
            if (enabled) {
                activeTool(toolName).ifPresent(target ->
                        requireDeclarativePolicy(target.toolName(), target.metaSpec(), target.httpSpec()));
            }
            return null;
        });
    }

    public void initializeAgent(AgentHeader agent, AgentSpec spec, Publication publication) {
        approvals.changeExtension(() -> {
            if (mapper.ensureAgent(agent, publication.rlzyId()) == 1) {
                mapper.insertAgent(agent.agentId(), 1, spec, publication);
            }
            return null;
        });
    }

    public void refreshDefaultName(AgentHeader agent, String previousName) {
        mapper.refreshDefaultName(agent, previousName);
    }

    public void refreshInitialAllowedRoles(AgentHeader agent, List<String> oldRoles, Publication publication) {
        mapper.refreshInitialAllowedRoles(agent, oldRoles, publication.rlzyId());
    }

    /** 在初始化事务里持有 Agent 行锁，避免检查期间覆盖管理员保存的草稿。 */
    public boolean initialAgentUnmodified(AgentHeader agent, Publication publication) {
        requireLocked(mapper.lockAgent(agent.agentId()));
        return mapper.initialAgentUnmodified(agent, publication);
    }

    public boolean hasApprovalFallback(String agentId, String toolName) {
        return approvals.hasAgentFallback(agentId, toolName);
    }

    public int publishAgent(AgentHeader agent, AgentSpec spec, Publication publication) {
        return publishAgent(agent, ignored -> spec, publication);
    }

    public int publishAgent(AgentHeader agent, IntFunction<AgentSpec> snapshot, Publication publication) {
        return approvals.changeExtension(() -> {
            mapper.ensureAgent(agent, publication.rlzyId());
            requireLocked(mapper.lockAgent(agent.agentId()));
            int revision = mapper.nextAgentRevision(agent.agentId());
            mapper.insertAgent(agent.agentId(), revision, snapshot.apply(revision), publication);
            requireRevision(mapper.activateAgent(agent.agentId(), revision, publication.rlzyId()));
            approvals.requireExposedRevision(agent.agentId());
            return revision;
        });
    }

    public int nextAgentRevision(String agentId) {
        return mapper.nextAgentRevision(agentId);
    }

    public Optional<AgentVersion> activeAgent(String agentId) {
        return Optional.ofNullable(mapper.activeAgent(agentId));
    }

    public Optional<AgentVersion> agent(String agentId, int revision) {
        return Optional.ofNullable(mapper.agent(agentId, revision));
    }

    public List<AgentHeader> enabledAgents() {
        return List.copyOf(mapper.enabledAgents());
    }

    // 发布和回滚与开启暴露共用配置锁，防止先开启再切换到含本地或交互工具的版本。
    public void activateAgent(String agentId, int revision, String rlzyId) {
        approvals.changeExtension(() -> {
            requireRevision(mapper.activateAgent(agentId, revision, rlzyId));
            approvals.requireExposedRevision(agentId);
            return null;
        });
    }

    public void setAgentEnabled(String agentId, boolean enabled, String rlzyId) {
        approvals.changeExtension(() -> {
            requireRevision(mapper.setAgentEnabled(agentId, enabled, rlzyId));
            return null;
        });
    }

    public void saveDraft(ConfigType type, String id, JsonNode specification, String rlzyId) {
        var draft = SpiChecks.jsonObject(specification, "draft");
        SpiChecks.text(rlzyId, "rlzy_id");
        int updated = switch (type) {
            case AGENT -> mapper.saveAgentDraft(id, draft, rlzyId);
            case SKILL -> mapper.saveSkillDraft(id, draft, rlzyId);
            case TOOL -> mapper.saveToolDraft(id, draft, rlzyId);
        };
        requireRevision(updated);
    }

    public <T> T inTransaction(Supplier<T> action) {
        return transactions.execute(tx -> action.get());
    }

    /** 冻结 Agent 的工具和 Skill 时共用审批锁，避免在发布过程中读到过期的扩展开关。 */
    public <T> T inApprovalConfigurationTransaction(Supplier<T> action) {
        return approvals.inConfigurationTransaction(action);
    }

    private static Optional<SkillVersion> verifiedSkill(SkillVersion version) {
        if (version != null && !contentHash(version.definition()).equals(version.contentHash())) {
            throw new AstraException(ErrorCode.E_LEDGER_INTEGRITY, "Skill 修订内容摘要不一致");
        }
        return Optional.ofNullable(version);
    }

    private static String contentHash(SkillDef skill) {
        return Sha256.hex(JcsCanonicalizer.canonicalize(JSON.valueToTree(skill)));
    }

    private static void requireLocked(String id) {
        if (id == null) {
            throw missing();
        }
    }

    private static void requireRevision(int affected) {
        if (affected != 1) {
            throw missing();
        }
    }

    private static AstraException missing() {
        return new AstraException(ErrorCode.E_SEAM_MISSING, "扩展配置或修订不存在");
    }

    private static void requireDeclarativePolicy(String toolName, JsonNode metadata, JsonNode http) {
        boolean readOnly = metadata.path("readOnly").asBoolean(false);
        boolean outward = metadata.path("outward").asBoolean(false);
        if (!toolName.startsWith("ext_hr_") || !metadata.path("readOnly").isBoolean()
                || !metadata.path("outward").isBoolean() || readOnly == outward
                || (outward && !"POST".equals(http.path("method").asText()))
                || !metadata.path("destructive").isBoolean() || metadata.path("destructive").asBoolean()
                || !Set.of("L1", "L2", "L3").contains(metadata.path("sensitivity").asText())) {
            throw new AstraException(ErrorCode.E_FORBIDDEN, "声明式工具必须为 L1 至 L3 只读或非破坏性外部写入");
        }
    }

    /** 草稿归属的版本目录。 */
    public enum ConfigType { AGENT, SKILL, TOOL }

    /** 管理发布操作的可信身份和修订说明。 */
    public record Publication(String rlzyId, String changelog) {
        public Publication {
            SpiChecks.text(rlzyId, "rlzy_id");
            changelog = changelog == null ? "" : changelog;
        }
    }

    /** Agent 标识、展示字段及入口角色。 */
    public record AgentHeader(String agentId, String name, String description, List<String> allowedRoles) {
        public AgentHeader {
            description = description == null ? "" : description;
            SpiChecks.text(agentId, "agentId");
            SpiChecks.text(name, "agent.name");
            allowedRoles = List.copyOf(SpiChecks.names(allowedRoles, "agent.allowedRoles"));
        }
    }

    /** 冻结的模型参数，保留 V1 表中的完整路由和预算字段。 */
    public record ModelSettings(String primaryModel, String fastModel, String compactionModel,
                                int maxSteps, int maxTokens, int contextWindow, boolean streaming) {
        public ModelSettings {
            SpiChecks.text(primaryModel, "primaryModel");
            SpiChecks.require(maxSteps > 0 && maxTokens > 0 && contextWindow > 0, "agent.modelBudget");
        }
    }

    /** 代理发布所需的完整静态快照，防御性复制两个 JSON 列。 */
    public record AgentSpec(ModelSettings model, String persona, String promptHash,
                            JsonNode boundSkills, JsonNode toolSnapshots, String toolsetFingerprint, JsonNode staticSections) {
        public AgentSpec {
            SpiChecks.require(model != null, "agent.model");
            SpiChecks.text(persona, "agent.persona");
            SpiChecks.text(promptHash, "agent.promptHash");
            SpiChecks.text(toolsetFingerprint, "agent.toolsetFingerprint");
            SpiChecks.require(boundSkills != null && boundSkills.isArray(), "agent.boundSkills");
            SpiChecks.require(toolSnapshots != null && toolSnapshots.isArray(), "agent.toolSnapshots");
            boundSkills = SpiChecks.json(boundSkills, "agent.boundSkills");
            toolSnapshots = SpiChecks.json(toolSnapshots, "agent.toolSnapshots");
            if (staticSections != null) {
                SpiChecks.require(staticSections.isArray(), "agent.staticSections");
                staticSections = staticSections.deepCopy();
            }
        }

        public AgentSpec(ModelSettings model, String persona, String promptHash,
                         JsonNode boundSkills, JsonNode toolSnapshots, String toolsetFingerprint) {
            this(model, persona, promptHash, boundSkills, toolSnapshots, toolsetFingerprint, null);
        }

        @Override public JsonNode staticSections() { return staticSections == null ? null : staticSections.deepCopy(); }
        @Override public JsonNode boundSkills() { return boundSkills.deepCopy(); }
        @Override public JsonNode toolSnapshots() { return toolSnapshots.deepCopy(); }
    }

    /** 已发布 Agent 行及冻结的静态配置。 */
    public record AgentVersion(String agentId, int revision, AgentSpec spec) {
    }

    /** 已发布 Skill 行，包含构造运行时定义所需的全部字段。 */
    public record SkillVersion(String skillId, String name, int revision,
                               String description, String markdownBody, ActivationMode activationMode, String contentHash) {
        public SkillVersion {
            description = description == null ? "" : description;
        }
        public SkillDef definition() {
            return new SkillDef(skillId, name, description, markdownBody, activationMode);
        }
    }

    /** 待发布声明式工具 JSON 快照，持久化入口校验安全元数据。 */
    public record ToolSpec(String toolName, String displayName, String description, JsonNode inputSchema,
                           JsonNode metaSpec, JsonNode httpSpec, String policyHash) {
        public ToolSpec {
            SpiChecks.text(toolName, "toolName");
            SpiChecks.text(displayName, "displayName");
            SpiChecks.text(description, "description");
            SpiChecks.text(policyHash, "policyHash");
            inputSchema = SpiChecks.jsonObject(inputSchema, "tool.inputSchema");
            metaSpec = SpiChecks.jsonObject(metaSpec, "tool.metaSpec");
            httpSpec = SpiChecks.jsonObject(httpSpec, "tool.httpSpec");
            requireDeclarativePolicy(toolName, metaSpec, httpSpec);
        }

        @Override public JsonNode inputSchema() { return inputSchema.deepCopy(); }
        @Override public JsonNode metaSpec() { return metaSpec.deepCopy(); }
        @Override public JsonNode httpSpec() { return httpSpec.deepCopy(); }
    }

    /** 已发布声明式工具修订，原 HTTP 策略不随当前指针移动。 */
    public record ToolVersion(String toolName, int revision, String description, JsonNode inputSchema,
                              JsonNode metaSpec, JsonNode httpSpec, String policyHash) {
        public ToolVersion {
            description = description == null ? "" : description;
            inputSchema = SpiChecks.jsonObject(inputSchema, "tool.inputSchema");
            metaSpec = SpiChecks.jsonObject(metaSpec, "tool.metaSpec");
            httpSpec = SpiChecks.jsonObject(httpSpec, "tool.httpSpec");
        }

        @Override public JsonNode inputSchema() { return inputSchema.deepCopy(); }
        @Override public JsonNode metaSpec() { return metaSpec.deepCopy(); }
        @Override public JsonNode httpSpec() { return httpSpec.deepCopy(); }
    }
}
