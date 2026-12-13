package com.company.hrms.astra.store.db.mapper;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/** 日用量事务投影及管理看板的数据库读模型。 */
@Mapper
public interface AdminReportMapper {
    String primaryModel(@Param("agentId") String agentId, @Param("revision") int revision);

    int increment(Usage usage);

    int insert(Usage usage);

    List<Usage> usage(@Param("query") UsageQuery query);

    List<Audit> audit(@Param("query") AuditQuery query);

    /** 按上海业务日以及可选部门、Agent、模型筛选用量。 */
    record UsageQuery(LocalDate from, LocalDate to, String deptId, String agentId, String model, int limit, int offset) {
    }

    /** 聚合行只包含部门级计数及网关报告的 Token。 */
    record Usage(LocalDate statDate, String deptId, String agentId, String model,
                 long turnCount, long inputTokens, long outputTokens) {
    }

    /** 管理审计从最新条目开始，用已有序号做稳定分页。 */
    record AuditQuery(Long beforeId, String targetType, int limit) {
    }

    /** 审计持久化原始投影，对外显示前裁剪详情字段。 */
    record Audit(long id, @JsonProperty("rlzy_id") String rlzyId, String action, String targetType, String targetId, JsonNode detail,
                 OffsetDateTime createdAt) {
    }
}
