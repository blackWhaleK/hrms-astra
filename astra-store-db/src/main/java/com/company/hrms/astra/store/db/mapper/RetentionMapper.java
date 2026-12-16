package com.company.hrms.astra.store.db.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.OffsetDateTime;
import java.util.List;

/** 保留期的数据库时间及批量删除语句，由清理服务管理事务。 */
@Mapper
public interface RetentionMapper {
    int insertLock(@Param("name") String name, @Param("owner") String owner, @Param("millis") long millis);

    int acquireLock(@Param("name") String name, @Param("owner") String owner, @Param("millis") long millis);

    int releaseLock(@Param("name") String name, @Param("owner") String owner, @Param("millis") long millis);

    OffsetDateTime cutoff(@Param("days") int days);

    List<String> lockExpiredSessions(@Param("cutoff") OffsetDateTime cutoff, @Param("limit") int limit);

    List<String> recheck(@Param("cutoff") OffsetDateTime cutoff, @Param("sessionKeys") List<String> sessionKeys);

    int deleteLeases(@Param("sessionKeys") List<String> sessionKeys);

    int deleteCommands(@Param("sessionKeys") List<String> sessionKeys);

    int deleteDecisions(@Param("sessionKeys") List<String> sessionKeys);

    int deleteRegisters(@Param("sessionKeys") List<String> sessionKeys);

    int deleteEvents(@Param("sessionKeys") List<String> sessionKeys);

    int deleteExpiredSessions(@Param("sessionKeys") List<String> sessionKeys);

    int deleteExpiredBlobs(@Param("cutoff") OffsetDateTime cutoff, @Param("limit") int limit);

    int deleteExpiredMcpAudit(@Param("cutoff") OffsetDateTime cutoff, @Param("limit") int limit);

    int deleteExpiredAudit(@Param("cutoff") OffsetDateTime cutoff, @Param("limit") int limit);
}
