package com.company.hrms.astra.store.db.mapper;

import com.company.hrms.astra.spi.tool.ToolMeta;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.List;
import java.util.Set;

/** MCP 目录和调用审计的无状态访问端口。配置写入由审批配置锁串行化。 */
@Mapper
public interface McpMapper {
    boolean hasApprovals(@Param("rlzyId") String rlzyId);
    String ownedSession(@Param("rlzyId") String rlzyId, @Param("approvalId") String approvalId,
                        @Param("sessionKey") String sessionKey);
    boolean fenced(@Param("rlzyId") String rlzyId, @Param("key") String key);

    Set<String> exposedNames();
    List<Published> published();
    int updateExposure(Exposure change);
    void insertExposure(Exposure change);
    void audit(Call call);
    List<Audit> audits(@Param("filter") Filter filter, @Param("limit") int limit, @Param("offset") long offset);

    /** 仅当前发布版本参与披露，草稿和 HTTP 请求模板不进入管理视图。 */
    record Published(String name, int revision, boolean enabled, ToolMeta meta) {}

    /** 由管理接口填入可信操作人。 */
    record Exposure(String toolName, boolean enabled, String rlzyId) {}

    enum Outcome { SUCCESS, REJECTED, PARKED, FAILED }

    /** 白名单刻意排除参数、结果正文和异常消息。 */
    record Call(String traceId, String rlzyId, String deptId, String toolName, boolean readOnly,
                Outcome outcome, String errorCode, String sessionKey, String decisionId, long durationMs) {}

    record Filter(String rlzyId, String toolName, Outcome outcome) {}

    /** 审计查询只关联当前状态，不展开审批内容。 */
    record Audit(long id, String traceId, @JsonProperty("rlzy_id") String rlzyId, String deptId,
                 String toolName, boolean readOnly, Outcome outcome, String errorCode, String sessionKey,
                 String decisionId, long durationMs, Instant createdAt, String runState, String decisionStatus) {}
}
