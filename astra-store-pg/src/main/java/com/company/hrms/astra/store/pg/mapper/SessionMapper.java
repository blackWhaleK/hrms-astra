package com.company.hrms.astra.store.pg.mapper;

import com.company.hrms.astra.ledger.LedgerHead;
import com.company.hrms.astra.protocol.Event;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/** 会话链头、行锁与活动状态的持久化接口，由 MyBatis 绑定当前事务。 */
@Mapper
public interface SessionMapper {
    Optional<SessionRow> load(@Param("sessionKey") String sessionKey);

    Optional<SessionRow> lock(@Param("sessionKey") String sessionKey);

    int create(@Param("start") Event start, @Param("agentId") String agentId,
               @Param("lastAgentRevision") int lastAgentRevision);

    int advance(@Param("sessionKey") String sessionKey, @Param("expectedSeq") long expectedSeq,
                @Param("update") HeadUpdate update);

    /** 从会话行恢复链头与写入所需的元数据。 */
    record SessionRow(long headSeq, String headDigest, int lastAgentRevision, String status) {
        public SessionRow {
            Objects.requireNonNull(status);
        }

        public LedgerHead head() {
            return new LedgerHead(headSeq, headDigest);
        }
    }

    /** 同一次追加提交所推进的会话元数据。 */
    record HeadUpdate(LedgerHead head, RunState runState, int lastAgentRevision, Instant at) {
        public HeadUpdate {
            Objects.requireNonNull(head);
            Objects.requireNonNull(runState);
            Objects.requireNonNull(at);
        }
    }

    /** 与 sessions.run_state 对齐的运行状态。 */
    enum RunState {
        IDLE, RUNNING, PARKED
    }
}
