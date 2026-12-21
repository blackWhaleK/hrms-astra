package com.company.hrms.astra.recruit.gateway;

import com.company.hrms.astra.recruit.model.ResumeSummary;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;

/** 按上海业务日生成固定样本，跨日无需重启，无共享可变数据或数据库依赖。 */
public final class MockRecruitGateway implements RecruitGateway {
    private final Clock clock;

    public MockRecruitGateway(Clock clock) {
        this.clock = clock.withZone(BUSINESS_ZONE);
    }

    @Override
    public List<ResumeSummary> recentResumes(String rlzyId, String keyword) {
        var today = LocalDate.now(clock);
        // 故意保留乱序、同日、窗口起点与过期记录，让模拟环境也经过真实的返回侧过滤。
        return List.of(
                new ResumeSummary("R003", "林辰", "13800005678", "Java 工程师", "D03", "研发部",
                        "本科", 5, "Spring Boot、Redis 与服务治理", today, "待筛选"),
                new ResumeSummary("R001", "周宁", "13800001001", "行政专员", "D01", "综合管理部",
                        "本科", 3, "公文写作与会务管理", today.minusDays(30), "已录用"),
                new ResumeSummary("R002", "沈悦", "13800001002", "招聘专员", "D02", "人力资源部",
                        "硕士", 4, "人才寻访与校园招聘", today, "初筛中"),
                new ResumeSummary("R004", "许晴", "13800001004", "运营分析师", "D04", "运营部",
                        "本科", 4, "SQL 与用户增长分析", today.minusDays(7), "一面"),
                new ResumeSummary("R005", "吴桐", "13800001005", "成本会计", "D05", "财务部",
                        "本科", 6, "成本核算与预算管理", today.minusDays(19), "复试"),
                new ResumeSummary("R006", "陆洋", "13800001006", "客服主管", "D06", "客户服务部",
                        "本科", 7, "服务质量管理与团队培训", today.minusDays(29), "待发录用通知"),
                new ResumeSummary("R007", "江月", "13800001007", "测试工程师", "D03", "研发部",
                        "硕士", 2, "自动化测试", today.minusDays(35), "已归档"),
                new ResumeSummary("R008", "张帆", "13800001008", "出纳", "D05", "财务部",
                        "专科", 3, "资金结算", today.minusDays(45), "已归档"));
    }
}
