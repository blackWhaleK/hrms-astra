package com.company.hrms.astra.recruit.plugin;

import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.protocol.Trust;
import com.company.hrms.astra.recruit.gateway.RecruitGateway;
import com.company.hrms.astra.recruit.model.ResumeSummary;
import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.spi.hrms.HrmsGateway;
import com.company.hrms.astra.spi.plugin.AstraPlugin;
import com.company.hrms.astra.spi.scope.DataScope;
import com.company.hrms.astra.spi.tool.DeferLoading;
import com.company.hrms.astra.spi.tool.ReplayPolicy;
import com.company.hrms.astra.spi.tool.Sensitivity;
import com.company.hrms.astra.spi.tool.ToolDef;
import com.company.hrms.astra.spi.tool.ToolInvocation;
import com.company.hrms.astra.spi.tool.ToolMeta;
import com.company.hrms.astra.spi.tool.ToolResult;
import com.company.hrms.astra.spi.tool.ToolSchema;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 可并发共享的只读招聘插件。时间、部门授权及结果排序均由本地决定。 */
public final class RecruitResumePlugin implements AstraPlugin {
    public static final String TOOL_NAME = "recruit_recent_resumes";
    public static final List<String> ROLES = List.of("MANAGER", "HRBP", "ADMIN");
    private static final int LOOKBACK_DAYS = 30;
    private static final int MAX_KEYWORD_LENGTH = 100;
    private static final String KEYWORD = "keyword";
    private static final JsonMapper JSON = JsonMapper.builder().addModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).build();
    private static final Comparator<ResumeSummary> ORDER = Comparator.comparing(ResumeSummary::appliedDate)
            .reversed().thenComparing(ResumeSummary::resumeId);

    private final RecruitGateway recruit;
    private final HrmsGateway hrms;
    private final Clock clock;
    private final List<ToolDef> tools;

    public RecruitResumePlugin(RecruitGateway recruit, HrmsGateway hrms, Clock clock) {
        this.recruit = recruit;
        this.hrms = hrms;
        this.clock = clock.withZone(RecruitGateway.BUSINESS_ZONE);
        var schema = JSON.createObjectNode().put("type", "object").put("additionalProperties", false);
        schema.putObject("properties").putObject(KEYWORD).put("type", "string")
                .put("minLength", 1).put("maxLength", MAX_KEYWORD_LENGTH);
        var definition = new ToolSchema(TOOL_NAME, "查询近一个月可见简历，可按姓名、应聘岗位或技能摘要搜索", schema);
        var meta = new ToolMeta(true, false, false, ReplayPolicy.SAFE, Sensitivity.L2, Set.copyOf(ROLES),
                Set.of(), DeferLoading.AUTO, ToolMeta.DEFAULT_INVALID_ARGUMENT_LIMIT);
        tools = List.of(new ToolDef(definition, meta, this::search));
    }

    private ToolResult search(ToolInvocation invocation) {
        var actor = invocation.actor();
        var scope = departments(actor);
        // 空授权不向上游发送全量查询。
        if (scope instanceof DataScope.DeptSet limited && limited.deptIds().isEmpty()) {
            return new ToolResult("[]", Trust.UNTRUSTED, null);
        }
        var today = LocalDate.now(clock);
        var start = today.minusDays(LOOKBACK_DAYS);
        String keyword = invocation.arguments().path(KEYWORD).asText("");
        String term = keyword.toLowerCase(Locale.ROOT);
        var visible = new ArrayList<ResumeSummary>();
        for (var resume : recruit.recentResumes(actor.rlzyId(), keyword)) {
            var date = resume.appliedDate();
            if (scope.allowsDepartment(resume.deptId()) && !date.isBefore(start) && !date.isAfter(today)
                    && matches(resume, term)) {
                visible.add(resume);
            }
        }
        visible.sort(ORDER);
        return new ToolResult(JSON.valueToTree(visible).toString(), Trust.UNTRUSTED, null);
    }

    private DataScope departments(Actor actor) {
        // 即使直接调用执行体，也必须在访问招聘网关前核验身份。经理与 HRBP 各自贡献授权部门。
        var roles = actor.roles();
        if (roles.contains("ADMIN")) {
            return new DataScope.All();
        }
        if (roles.stream().noneMatch(ROLES::contains)) {
            throw new AstraException(ErrorCode.E_FORBIDDEN, "当前角色无权查询简历");
        }
        var departments = new HashSet<String>();
        if (roles.contains("MANAGER") && SpiChecks.hasText(actor.deptId())) {
            departments.add(actor.deptId());
        }
        if (roles.contains("HRBP")) {
            departments.addAll(hrms.hrbpScope(actor.rlzyId()).deptIds());
        }
        return new DataScope.DeptSet(departments, Map.of());
    }

    private static boolean matches(ResumeSummary resume, String term) {
        return term.isEmpty() || resume.candidateName().toLowerCase(Locale.ROOT).contains(term)
                || resume.jobTitle().toLowerCase(Locale.ROOT).contains(term)
                || resume.skillsSummary().toLowerCase(Locale.ROOT).contains(term);
    }

    @Override public String pluginId() { return "recruit.resume"; }
    @Override public String version() { return "1.0.0"; }
    @Override public String name() { return "招聘简历"; }
    @Override public String description() { return "按授权部门筛选近一个月投递的候选人简历"; }
    @Override public List<ToolDef> tools() { return tools; }
}
