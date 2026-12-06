package com.company.hrms.astra.hr.policy;

import com.company.hrms.astra.store.pg.mapper.PolicyDocumentMapper.Document;

import java.util.List;

final class MockPolicyDocuments {
    private MockPolicyDocuments() {
    }

    static List<Document> documents() {
        return List.of(
                policy("annual-leave", "年假与调休管理办法", "leave", "ALL", """
                        # 年假与调休管理办法
                        ## 使用与申请
                        请先查询年假余额，确认可用天数后提交申请。调休余额与年假分别核算。
                        ## 跨年度处理
                        年假结转以 HR 通知公布的适用日期为准。余额有异议时，可联系所在部门的 HRBP 核验。
                        """),
                policy("sick-leave", "病假申请指引", "leave", "ALL", """
                        # 病假申请指引
                        ## 申请步骤
                        说明休假日期，按要求提交证明材料。证明材料仅供授权人员核验。
                        ## 紧急情况
                        无法提前申请时，应先按团队约定告知负责人，并在返回后补办。
                        """),
                policy("attendance", "考勤与补卡规范", "attendance", "ALL", """
                        # 考勤与补卡规范
                        ## 日常打卡
                        上下班分别打卡。出现迟到或缺卡时，先核对当日排班与原始记录。
                        ## 补卡说明
                        提交补卡申请时填写缺失方向、日期和事由。申请通过后由考勤管理员复核。
                        """),
                policy("payslip", "工资条查看说明", "payroll", "ALL", """
                        # 工资条查看说明
                        ## 安全查看
                        工资条仅可由本人在受控界面查看。请妥善保管个人薪酬信息。
                        ## 疑问处理
                        核对月份和薪酬项目后联系薪酬专员。请勿在公开群组粘贴工资条明细。
                        """),
                policy("onboarding", "员工入职资料指引", "employment", "ALL", """
                        # 员工入职资料指引
                        ## 入职前准备
                        依据入职通知提交必要材料，并确认报到地点和时间。
                        ## 到岗后办理
                        在指定渠道完成账号开通、信息复核与入职培训。
                        """),
                policy("benefits", "员工福利咨询指引", "benefits", "ALL", """
                        # 员工福利咨询指引
                        ## 适用范围
                        福利项目以所在地区和适用用工类型为准。
                        ## 咨询方式
                        提交咨询时说明所属地点与所涉福利项目，无需提交完整证件号码。
                        """),
                policy("team-attendance", "团队考勤核查指引", "attendance", "MANAGER", """
                        # 团队考勤核查指引
                        ## 每日核查
                        查看管辖团队的出勤、休假及异常汇总。核对异常前先检查排班变更。
                        ## 跟进流程
                        通过本人或授权 HR 处理异常。分享团队汇总时避免披露个人证明材料。
                        """),
                policy("headcount", "编制报表口径", "organization", "HR", """
                        # 编制报表口径
                        ## 汇总范围
                        只统计授权部门已登记的在岗人员，按员工所属部门归并。
                        ## 跨部门核对
                        按同一统计日期核对人员归属，经授权后共享汇总数据。
                        """));
    }

    private static Document policy(String id, String title, String category, String visibility, String markdown) {
        return new Document("mock-" + id, title, category, visibility, "v1", markdown);
    }
}
