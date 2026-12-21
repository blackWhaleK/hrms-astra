package com.company.hrms.astra.recruit.gateway;

import com.company.hrms.astra.recruit.model.ResumeSummary;

import java.time.ZoneId;
import java.util.List;

/** 无状态招聘读取端口。上游只提供候选集，最终可见范围由插件统一复核。 */
@FunctionalInterface
public interface RecruitGateway {
    ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");

    List<ResumeSummary> recentResumes(String rlzyId, String keyword);
}
