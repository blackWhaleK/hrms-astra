package com.company.hrms.astra.hr;

import com.company.hrms.astra.core.ToolGate;
import com.company.hrms.astra.hr.gateway.MockHrmsGateway;
import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.protocol.Trust;
import com.company.hrms.astra.recruit.gateway.MockRecruitGateway;
import com.company.hrms.astra.recruit.model.ResumeSummary;
import com.company.hrms.astra.recruit.plugin.RecruitResumePlugin;
import com.company.hrms.astra.spi.plugin.PluginDefinition;
import com.company.hrms.astra.spi.tool.Sensitivity;
import com.company.hrms.astra.spi.tool.ToolDef;
import com.company.hrms.astra.spi.tool.ToolInvocation;
import com.company.hrms.astra.store.db.DbMockHrmsSeed;
import com.company.hrms.astra.store.db.mapper.MockHrmsDataMapper;
import com.company.hrms.astra.store.db.mapper.MockHrmsOrganizationMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RecruitResumePluginTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-20T16:00:00Z"), ZoneOffset.UTC);
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 21);
    private static final Actor ADMIN = new Actor("RL000001", "管理员", "D01", "综合管理部", List.of("ADMIN"));
    private static final JsonMapper JSON = new JsonMapper();

    private final MockRecruitGateway mock = new MockRecruitGateway(CLOCK);
    private final HrTestDatabase database = new HrTestDatabase();
    private final AnnotationConfigApplicationContext context = database.open();
    private MockHrmsGateway hrms;
    private ToolDef tool;

    @BeforeAll
    void prepare() {
        context.getBean(DbMockHrmsSeed.class).initialize();
        hrms = new MockHrmsGateway(context.getBean(MockHrmsOrganizationMapper.class),
                context.getBean(MockHrmsDataMapper.class), CLOCK);
        var plugin = new RecruitResumePlugin(mock, hrms, CLOCK);
        assertThat(PluginDefinition.from(plugin).pluginId()).isEqualTo("recruit.resume");
        tool = plugin.tools().get(0);
    }

    @AfterAll
    void close() {
        context.close();
        database.close();
    }

    @Test
    void disclosesOnlyOneOptionalKeywordAndRejectsEmployeesBeforeCallingRecruit() {
        assertThat(tool.name()).isEqualTo("recruit_recent_resumes");
        assertThat(tool.meta().readOnly()).isTrue();
        assertThat(tool.meta().sensitivity()).isEqualTo(Sensitivity.L2);
        assertThat(tool.meta().requiredRoles()).containsExactlyInAnyOrder("MANAGER", "HRBP", "ADMIN");
        var employee = hrms.getIdentity("RL000009").orElseThrow().actor();
        assertThat(ToolGate.visible(tool, employee)).isFalse();
        var guarded = new RecruitResumePlugin((id, term) -> {
            throw new AssertionError("越权请求不应访问网关");
        }, hrms, CLOCK).tools().get(0);
        assertThatExceptionOfType(AstraException.class).isThrownBy(() -> search(guarded, employee, "{}"))
                .satisfies(error -> assertThat(error.code()).isEqualTo(ErrorCode.E_FORBIDDEN));
        ToolGate.validate(tool.schema(), keyword("a".repeat(100)));
        for (String invalid : List.of(keyword(""), keyword("a".repeat(101)), "{\"keyword\":1}", "{\"deptId\":\"D02\"}")) {
            assertThatExceptionOfType(AstraException.class).isThrownBy(() -> ToolGate.validate(tool.schema(), invalid));
        }
    }

    @Test
    void filtersAtShanghaiMidnightAndSortsByDateThenIdWithoutExposingPhones() throws IOException {
        var seeds = mock.recentResumes(ADMIN.rlzyId(), "");
        assertThat(seeds).isEqualTo(mock.recentResumes(ADMIN.rlzyId(), ""));
        assertThat(seeds).extracting(ResumeSummary::appliedDate)
                .contains(TODAY, TODAY.minusDays(30), TODAY.minusDays(35), TODAY.minusDays(45));
        var results = search(tool, ADMIN, "{}");
        assertThat(results).extracting(row -> row.path("resumeId").asText())
                .containsExactly("R002", "R003", "R004", "R005", "R006", "R001");
        assertThat(results.get(0).path("appliedDate").asText()).isEqualTo(TODAY.toString());
        assertThat(results.get(1).path("maskedPhone").asText()).isEqualTo("138****5678");
        assertThat(results.toString()).doesNotContainPattern("[0-9]{11}").doesNotContain("\"phone\"");
    }

    @Test
    void rejectsBothOutsideDatesAndMatchesOnlyNamePositionOrSkills() throws IOException {
        var custom = new RecruitResumePlugin((id, term) -> List.of(
                sample("A", TODAY.plusDays(1)), sample("B", TODAY.minusDays(31)), sample("C", TODAY)), hrms, CLOCK);
        assertThat(search(custom.tools().get(0), ADMIN, keyword("aLiCe")))
                .extracting(row -> row.path("resumeId").asText()).containsExactly("C");
        for (String term : List.of("林辰", "jAvA", "REDIS")) {
            assertThat(search(tool, ADMIN, keyword(term))).extracting(row -> row.path("resumeId").asText())
                    .containsExactly("R003");
        }
        assertThat(search(tool, ADMIN, keyword("研发部"))).isEmpty();
    }

    @Test
    void combinesManagerDepartmentWithTrustedHrbpScopeAndDeniesUnknownDepartment() throws IOException {
        var manager = new Actor("RL000004", "经理", "D04", "运营部", List.of("MANAGER"));
        var hrbp = hrms.getIdentity("RL000007").orElseThrow().actor();
        var both = new Actor(hrbp.rlzyId(), hrbp.name(), "D04", "运营部", List.of("MANAGER", "HRBP"));
        var unknown = new Actor("RL000004", "经理", null, null, List.of("MANAGER"));
        assertThat(search(tool, manager, "{}")).extracting(row -> row.path("deptId").asText()).containsExactly("D04");
        assertThat(search(tool, hrbp, "{}")).extracting(row -> row.path("deptId").asText()).containsExactly("D02", "D03");
        assertThat(search(tool, both, "{}")).extracting(row -> row.path("deptId").asText())
                .containsExactly("D02", "D03", "D04");
        assertThat(search(tool, unknown, "{}")).isEmpty();
        assertThat(search(tool, manager, keyword("Java"))).isEmpty();
    }

    private static ResumeSummary sample(String id, LocalDate date) {
        return new ResumeSummary(id, "Alice", null, "开发", "D03", "研发部", "本科", 2, "Java", date, "初筛");
    }

    private static String keyword(String term) {
        return JSON.createObjectNode().put("keyword", term).toString();
    }

    private static JsonNode search(ToolDef definition, Actor actor, String raw) throws IOException {
        var args = ToolGate.validate(definition.schema(), raw);
        var result = definition.handler().execute(new ToolInvocation("session", actor, "call", args, null));
        assertThat(result.trust()).isEqualTo(Trust.UNTRUSTED);
        return JSON.readTree(result.summaryText());
    }
}
