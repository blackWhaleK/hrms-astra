package com.company.hrms.astra.hr.plugin;

import com.company.hrms.astra.hr.security.FieldMask;
import com.company.hrms.astra.spi.hrms.HrmsGateway;
import com.company.hrms.astra.spi.hrms.HrmsGateway.ReadOperation;
import com.company.hrms.astra.spi.plugin.AstraPlugin;
import com.company.hrms.astra.spi.tool.Sensitivity;
import com.company.hrms.astra.spi.tool.ToolDef;
import com.company.hrms.astra.spi.tool.ToolSchema;

import java.util.List;
import java.util.Set;

import static com.company.hrms.astra.hr.plugin.HrReadTools.*;

/** 档案与组织插件。档案在生成模型摘要前执行列级脱敏。 */
public final class HrProfilePlugin implements AstraPlugin {
    private static final List<FieldMask.Rule> PROFILE_MASKS = List.of(
            new FieldMask.Rule(List.of("phone"), FieldMask.Kind.PHONE),
            new FieldMask.Rule(List.of("identity_number"), FieldMask.Kind.IDENTITY_NUMBER));
    private final List<ToolDef> tools;

    public HrProfilePlugin(HrmsGateway gateway) {
        tools = List.of(
                profile(gateway, ReadOperation.MY_PROFILE, schema("hr_my_profile", "查询本人的员工档案"), EVERY_ROLE),
                read(gateway, ReadOperation.ORG_TREE, schema("hr_org_tree", "查询管辖范围内的组织树"),
                        Sensitivity.L2, EVERY_ROLE),
                read(gateway, ReadOperation.EMPLOYEE_SEARCH,
                        schema("hr_employee_search", "在管辖范围内按姓名或人员标识查找员工", QUERY, DEPT),
                        Sensitivity.L2, SUPERVISORS),
                profile(gateway, ReadOperation.EMPLOYEE_PROFILE,
                        requiring(schema("hr_employee_profile", "查询管辖范围内员工的脱敏档案", TARGET), TARGET),
                        SUPERVISORS),
                read(gateway, ReadOperation.HEADCOUNT_REPORT,
                        schema("hr_headcount_report", "按部门查询管辖范围内的在岗人数", DEPT), Sensitivity.L2, HR),
                HrWriteTools.contact(gateway), HrWriteTools.onboarding(gateway), HrWriteTools.transfer(gateway));
    }

    private static ToolDef profile(HrmsGateway gateway, ReadOperation operation,
                                   ToolSchema schema, Set<String> roles) {
        return define(schema, Sensitivity.L3, roles, invocation -> {
            var profile = fetch(gateway, operation, invocation);
            boolean self = invocation.actor().rlzyId().equals(target(invocation));
            return result(FieldMask.apply(profile, PROFILE_MASKS, self));
        });
    }

    @Override public String pluginId() { return "hrms.profile"; }
    @Override public String version() { return "1.0.0"; }
    @Override public String name() { return "员工档案与组织"; }
    @Override public String description() { return "员工档案、组织树和编制报表"; }
    @Override public List<ToolDef> tools() { return tools; }
}
