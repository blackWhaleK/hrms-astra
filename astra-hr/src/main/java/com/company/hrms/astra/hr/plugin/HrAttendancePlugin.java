package com.company.hrms.astra.hr.plugin;

import com.company.hrms.astra.spi.hrms.HrmsGateway;
import com.company.hrms.astra.spi.hrms.HrmsGateway.ReadOperation;
import com.company.hrms.astra.spi.plugin.AstraPlugin;
import com.company.hrms.astra.spi.skill.ActivationMode;
import com.company.hrms.astra.spi.skill.BuiltInSkill;
import com.company.hrms.astra.spi.skill.SkillDef;
import com.company.hrms.astra.spi.tool.Sensitivity;
import com.company.hrms.astra.spi.tool.ToolDef;

import java.util.List;

import static com.company.hrms.astra.hr.plugin.HrReadTools.*;

/** 假期与考勤插件，外部申请经审批后由网关执行。 */
public final class HrAttendancePlugin implements AstraPlugin {
    private final List<ToolDef> tools;

    public HrAttendancePlugin(HrmsGateway gateway) {
        tools = List.of(
                read(gateway, ReadOperation.LEAVE_BALANCE, schema("hr_leave_balance", "查询假期余额", TARGET),
                        Sensitivity.L2, EVERY_ROLE),
                read(gateway, ReadOperation.LEAVE_RECORDS,
                        schema("hr_leave_records", "查询时间范围内的休假记录", TARGET, START_DATE, END_DATE),
                        Sensitivity.L2, EVERY_ROLE),
                read(gateway, ReadOperation.ATTENDANCE_RECORDS,
                        schema("hr_attendance_records", "查询时间范围内的考勤及异常记录", TARGET, START_DATE, END_DATE),
                        Sensitivity.L2, EVERY_ROLE),
                read(gateway, ReadOperation.TEAM_OVERVIEW,
                        schema("hr_team_overview", "汇总管辖范围内指定日期的考勤和休假", WORK_DATE),
                        Sensitivity.L2, SUPERVISORS),
                HrWriteTools.leave(gateway), HrWriteTools.correction(gateway));
    }

    @Override public String pluginId() { return "hrms.attendance"; }
    @Override public String version() { return "1.0.0"; }
    @Override public String name() { return "考勤与假期"; }
    @Override public String description() { return "假期余额、考勤记录和团队出勤概览"; }
    @Override public List<ToolDef> tools() { return tools; }

    @Override
    public List<BuiltInSkill> builtInSkills() {
        return List.of(
                new BuiltInSkill(new SkillDef("hr-leave-review", "假期核查", "查询假期余额与休假记录时使用",
                        "先确认假期类型和时间范围，再分别核对余额与已批准的休假记录。余额有争议时引用适用制度。",
                        ActivationMode.ON_DEMAND)),
                new BuiltInSkill(new SkillDef("hr-attendance-review", "出勤核查", "处理缺卡、迟到和团队出勤时使用",
                        "先确认日期与人员范围，查看考勤记录或团队汇总。说明记录状态并注明适用制度。",
                        ActivationMode.ON_DEMAND)));
    }
}
