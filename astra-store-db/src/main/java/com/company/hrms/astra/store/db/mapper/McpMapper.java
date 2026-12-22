package com.company.hrms.astra.store.db.mapper;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.List;

/** MCP 目录和调用审计的无状态访问端口。配置写入由审批配置锁串行化。 */
@Mapper
public interface McpMapper {
    boolean hasApprovals(@Param("agentId") String agentId, @Param("rlzyId") String rlzyId);
    String ownedSession(@Param("agentId") String agentId, @Param("rlzyId") String rlzyId,
                        @Param("approvalId") String approvalId, @Param("sessionKey") String sessionKey);
    boolean fenced(@Param("rlzyId") String rlzyId, @Param("key") String key);

    boolean exists(@Param("agentId") String agentId);
    List<SceneRow> scenes(@Param("agentId") String agentId);
    boolean declarativeEnabled(@Param("toolName") String toolName);
    int updateExposure(Exposure change);
    void insertExposure(Exposure change);
    void audit(Call call);
    List<Audit> audits(@Param("filter") Filter filter, @Param("limit") int limit, @Param("offset") long offset);

    /** 单次联查开关与生效版本，避免场景指针和快照来自不同修订。 */
    record SceneRow(String agentId, String name, String description, List<String> allowedRoles, int activeRevision,
                    boolean enabled, boolean exposed, JsonNode snapshots, String fingerprint) {}

    /** 由管理接口填入可信操作人。 */
    record Exposure(String agentId, boolean enabled, String rlzyId) {}

    enum Outcome { SUCCESS, REJECTED, PARKED, FAILED }

    /** 白名单刻意排除参数、结果正文和异常消息。 */
    record Call(String traceId, String agentId, String rlzyId, String deptId, String toolName, boolean readOnly,
                Outcome outcome, String errorCode, String sessionKey, String decisionId, long durationMs) {}

    record Filter(String agentId, String rlzyId, String toolName, Outcome outcome) {}

    /** 审计查询只关联当前状态，不展开审批内容。 */
    record Audit(long id, String traceId, String agentId, @JsonProperty("rlzy_id") String rlzyId, String deptId,
                 String toolName, boolean readOnly, Outcome outcome, String errorCode, String sessionKey,
                 String decisionId, long durationMs, Instant createdAt, String runState, String decisionStatus) {}
}
