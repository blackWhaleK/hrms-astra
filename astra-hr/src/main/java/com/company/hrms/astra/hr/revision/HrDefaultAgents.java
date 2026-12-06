package com.company.hrms.astra.hr.revision;

import com.company.hrms.astra.hr.revision.HrExtensionCatalog.AgentDraft;
import com.company.hrms.astra.store.pg.PgExtensionCatalog.AgentHeader;
import com.company.hrms.astra.store.pg.PgExtensionCatalog.ModelSettings;
import com.company.hrms.astra.store.pg.PgExtensionCatalog.Publication;

import static com.company.hrms.astra.spi.hrms.HrmsGateway.WriteOperation.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 安装标准 HR Agent，并为未修改的出厂只读版本发布受审批保护的新修订。 */
public final class HrDefaultAgents {
    private static final int DEFAULT_MAX_STEPS = 8;
    private static final int DEFAULT_MAX_TOKENS = 32_000;
    private static final int DEFAULT_CONTEXT_WINDOW = 32_000;
    private static final Publication INITIAL = new Publication("system", "安装标准 HR Agent v1");
    private static final List<String> SELF_TOOLS = List.of("hr_policy_search", "hr_my_profile", "hr_org_tree",
            "hr_leave_balance", "hr_leave_records", "hr_attendance_records", "hr_payslip");
    private static final List<String> MANAGER_TOOLS = plus(SELF_TOOLS,
            "hr_employee_search", "hr_employee_profile", "hr_team_overview");
    private static final List<String> HRBP_TOOLS = plus(MANAGER_TOOLS, "hr_headcount_report");

    private static final List<String> SELF_WRITES = List.of(LEAVE_APPLY.toolName(), ATTENDANCE_CORRECTION_APPLY.toolName(),
            CONTACT_UPDATE.toolName());
    private static final List<String> HRBP_WRITES = List.of(ONBOARDING_CREATE.toolName(), TRANSFER_APPLY.toolName());

    private final HrExtensionCatalog catalog;

    public HrDefaultAgents(HrExtensionCatalog catalog) {
        this.catalog = Objects.requireNonNull(catalog);
    }

    /** 显式初始化只读预置版本，供未选择模拟模式的调用方使用。 */
    public void initialize(String primaryModel) {
        initialize(primaryModel, false);
    }

    public void initialize(String primaryModel, boolean mock) {
        var model = new ModelSettings(primaryModel, null, null, DEFAULT_MAX_STEPS, DEFAULT_MAX_TOKENS,
                DEFAULT_CONTEXT_WINDOW, true);
        var self = new AgentHeader("hr-self-service", "员工自助助手", "查询本人资料和 HR 制度",
                List.of("EMPLOYEE", "MANAGER", "HRBP", "ADMIN"));
        var manager = new AgentHeader("hr-manager-copilot", "部门经理助手", "查询本人及下属资料和团队概览",
                List.of("MANAGER", "ADMIN"));
        var workbench = new AgentHeader("hr-bp-workbench", "HRBP 专员助手", "查询授权组织与编制",
                List.of("HRBP", "ADMIN"));
        var writes = mock ? Map.of(self.agentId(), SELF_WRITES, manager.agentId(), SELF_WRITES,
                workbench.agentId(), HRBP_WRITES) : Map.<String, List<String>>of();
        catalog.initializeDefaults(List.of(
                new AgentDraft(self, model, "帮助员工查阅本人资料、考勤假期和适用制度。提供制度出处，指引本人在安全卡片查看工资条。",
                        SELF_TOOLS, List.of("hr-leave-review")),
                new AgentDraft(manager, model, "在本人与下属范围内查询，优先用团队汇总回答出勤问题。保留个人字段的脱敏结果。",
                        MANAGER_TOOLS, List.of("hr-attendance-review")),
                new AgentDraft(workbench, model, "根据自身数据范围查询组织、员工和编制。优先使用汇总数据并注明统计口径。",
                        HRBP_TOOLS, List.of("hr-leave-review", "hr-attendance-review"))), INITIAL,
                Map.of(self.agentId(), List.of("EMPLOYEE"), manager.agentId(), List.of("MANAGER")), writes);
    }

    private static List<String> plus(List<String> base, String... names) {
        var all = new ArrayList<>(base);
        all.addAll(List.of(names));
        return List.copyOf(all);
    }
}
