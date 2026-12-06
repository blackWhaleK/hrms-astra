package com.company.hrms.astra.store.pg;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.spi.skill.ActivationMode;
import com.company.hrms.astra.spi.skill.SkillDef;
import com.company.hrms.astra.store.pg.PgExtensionCatalog.AgentHeader;
import com.company.hrms.astra.store.pg.PgExtensionCatalog.AgentSpec;
import com.company.hrms.astra.store.pg.PgExtensionCatalog.ConfigType;
import com.company.hrms.astra.store.pg.PgExtensionCatalog.ModelSettings;
import com.company.hrms.astra.store.pg.PgExtensionCatalog.Publication;
import com.company.hrms.astra.store.pg.PgExtensionCatalog.ToolSpec;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class PgExtensionCatalogTest {
    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;
    private static final Publication PUBLICATION = new Publication("RL000001", "测试发布");
    private static final String HASH = "a".repeat(64);

    @Test
    void persistsTheThreeVersionFamiliesAndKeepsExactRevisionsAfterPointerChanges() {
        try (var database = new PgTestDatabase(); var first = database.startStoreContext();
             var second = database.startStoreContext()) {
            var writer = first.getBean(PgExtensionCatalog.class);
            var reader = second.getBean(PgExtensionCatalog.class);
            assertThat(reader.pluginEnabled("hrms.profile")).isTrue();
            writer.setPluginEnabled("hrms.profile", false, PUBLICATION.rlzyId());
            assertThat(reader.pluginEnabled("hrms.profile")).isFalse();

            var skill = new SkillDef("sop", "休假 SOP", "说明", "第一版", ActivationMode.ALWAYS);
            writer.initializeSkill(skill, PUBLICATION);
            writer.initializeSkill(skill, PUBLICATION);
            assertThat(writer.publishSkill(new SkillDef("sop", "休假 SOP", "说明", "第二版", ActivationMode.ON_DEMAND),
                    PUBLICATION)).isEqualTo(2);
            assertThat(reader.activeSkill("sop").orElseThrow().revision()).isEqualTo(2);
            assertThat(reader.skill("sop", 1).orElseThrow().definition()).isEqualTo(skill);
            writer.activateSkill("sop", 1, PUBLICATION.rlzyId());
            assertThat(reader.activeSkill("sop").orElseThrow().definition()).isEqualTo(skill);

            assertThat(writer.publishTool(tool("/lookup"), PUBLICATION)).isEqualTo(1);
            assertThat(writer.publishTool(tool("/lookup2"), PUBLICATION)).isEqualTo(2);
            assertThat(reader.activeTool("ext_hr_lookup").orElseThrow().revision()).isEqualTo(2);
            assertThat(reader.tool("ext_hr_lookup", 1).orElseThrow().httpSpec().path("pathTemplate").asText())
                    .isEqualTo("/lookup");
            writer.activateTool("ext_hr_lookup", 1, PUBLICATION.rlzyId());
            assertThat(reader.activeTool("ext_hr_lookup").orElseThrow().revision()).isEqualTo(1);

            var head = new AgentHeader("hr-test", "测试助理", null, List.of("MANAGER", "EMPLOYEE"));
            writer.initializeAgent(head, spec("第一版"), PUBLICATION);
            writer.initializeAgent(head, spec("重复初始化"), PUBLICATION);
            assertThat(reader.enabledAgents()).containsExactly(head);
            writer.saveDraft(ConfigType.AGENT, "hr-test", JSON.objectNode().put("persona", "草稿"), PUBLICATION.rlzyId());
            assertThat(reader.activeAgent("hr-test").orElseThrow().spec()).isEqualTo(spec("第一版"));
            assertThat(writer.publishAgent(head, spec("第二版"), PUBLICATION)).isEqualTo(2);
            assertThat(reader.activeAgent("hr-test").orElseThrow().spec()).isEqualTo(spec("第二版"));
            assertThat(reader.agent("hr-test", 1).orElseThrow().spec()).isEqualTo(spec("第一版"));
            writer.activateAgent("hr-test", 1, PUBLICATION.rlzyId());
            assertThat(reader.activeAgent("hr-test").orElseThrow().revision()).isEqualTo(1);
            assertThatExceptionOfType(AstraException.class)
                    .isThrownBy(() -> writer.activateAgent("hr-test", 3, PUBLICATION.rlzyId()))
                    .satisfies(error -> assertThat(error.code()).isEqualTo(ErrorCode.E_SEAM_MISSING));

            var concurrentA = CompletableFuture.supplyAsync(() -> writer.publishAgent(head, spec("并发 A"), PUBLICATION));
            var concurrentB = CompletableFuture.supplyAsync(() -> reader.publishAgent(head, spec("并发 B"), PUBLICATION));
            assertThat(List.of(concurrentA.join(), concurrentB.join())).containsExactlyInAnyOrder(3, 4);
            assertThat(reader.activeAgent("hr-test").orElseThrow().revision()).isEqualTo(4);
        }
    }

    private static ToolSpec tool(String path) {
        var metadata = JSON.objectNode().put("readOnly", true).put("destructive", false)
                .put("outward", false).put("sensitivity", "L2");
        return new ToolSpec("ext_hr_lookup", "查档", "查档", JSON.objectNode().put("type", "object"), metadata,
                JSON.objectNode().put("method", "GET").put("pathTemplate", path), HASH);
    }

    private static AgentSpec spec(String persona) {
        var skills = JSON.arrayNode();
        skills.addObject().put("skillId", "sop").put("revisionNo", 1).put("activationMode", "ALWAYS");
        return new AgentSpec(new ModelSettings("primary", null, "compress", 8, 32000, 32000, true),
                persona, HASH, skills, JSON.arrayNode(), HASH);
    }
}
