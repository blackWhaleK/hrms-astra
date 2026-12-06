package com.company.hrms.astra.store.pg.mapper;

import com.company.hrms.astra.store.pg.PgExtensionCatalog.AgentSpec;
import com.company.hrms.astra.store.pg.PgExtensionCatalog.AgentVersion;
import com.company.hrms.astra.store.pg.PgExtensionCatalog.AgentHeader;
import com.company.hrms.astra.store.pg.PgExtensionCatalog.Publication;
import com.company.hrms.astra.store.pg.PgExtensionCatalog.SkillVersion;
import com.company.hrms.astra.store.pg.PgExtensionCatalog.ToolSpec;
import com.company.hrms.astra.store.pg.PgExtensionCatalog.ToolVersion;
import com.company.hrms.astra.spi.skill.SkillDef;
import com.fasterxml.jackson.databind.JsonNode;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/** 扩展配置的版本与生效指针访问，由 MyBatis 管理连接。 */
@Mapper
public interface ExtensionCatalogMapper {
    void setPluginEnabled(@Param("id") String pluginId, @Param("enabled") boolean enabled, @Param("rlzyId") String rlzyId);

    Boolean pluginEnabled(String pluginId);

    int ensureSkill(@Param("skill") SkillDef skill, @Param("sourceType") String sourceType, @Param("rlzyId") String rlzyId);

    String lockSkill(String id);

    int nextSkillRevision(String id);

    void insertSkill(@Param("skill") SkillDef skill, @Param("revision") int revision, @Param("hash") String hash,
                     @Param("publication") Publication publication);

    SkillVersion activeSkill(String id);

    SkillVersion skill(@Param("id") String id, @Param("revision") int revision);

    int activateSkill(@Param("id") String id, @Param("revision") int revision, @Param("rlzyId") String rlzyId);

    void ensureTool(@Param("tool") ToolSpec tool, @Param("rlzyId") String rlzyId);

    String lockTool(String id);

    int nextToolRevision(String id);

    void insertTool(@Param("tool") ToolSpec tool, @Param("revision") int revision, @Param("publication") Publication publication);

    ToolVersion activeTool(String id);

    ToolVersion tool(@Param("id") String id, @Param("revision") int revision);

    int activateTool(@Param("id") String id, @Param("revision") int revision, @Param("rlzyId") String rlzyId);

    int setToolEnabled(@Param("id") String toolName, @Param("enabled") boolean enabled, @Param("rlzyId") String rlzyId);

    int ensureAgent(@Param("agent") AgentHeader agent, @Param("rlzyId") String rlzyId);

    int refreshInitialAllowedRoles(@Param("agent") AgentHeader agent, @Param("oldRoles") List<String> oldRoles,
                                   @Param("rlzyId") String rlzyId);

    String lockAgent(String id);

    boolean initialAgentUnmodified(@Param("agent") AgentHeader agent, @Param("publication") Publication publication);

    int nextAgentRevision(String id);

    void insertAgent(@Param("id") String id, @Param("revision") int revision, @Param("spec") AgentSpec spec,
                     @Param("publication") Publication publication);

    AgentVersion activeAgent(String id);

    AgentVersion agent(@Param("id") String id, @Param("revision") int revision);

    List<AgentHeader> enabledAgents();

    int activateAgent(@Param("id") String id, @Param("revision") int revision, @Param("rlzyId") String rlzyId);

    int setAgentEnabled(@Param("id") String agentId, @Param("enabled") boolean enabled, @Param("rlzyId") String rlzyId);

    int saveAgentDraft(@Param("id") String id, @Param("draft") JsonNode draft, @Param("rlzyId") String rlzyId);

    int saveSkillDraft(@Param("id") String id, @Param("draft") JsonNode draft, @Param("rlzyId") String rlzyId);

    int saveToolDraft(@Param("id") String id, @Param("draft") JsonNode draft, @Param("rlzyId") String rlzyId);
}
