package com.company.hrms.astra.store.pg.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.OffsetDateTime;
import java.util.List;

/** 保留期的数据库时间及批量删除语句，由清理服务管理事务。 */
@Mapper
public interface RetentionMapper {
    OffsetDateTime cutoff(@Param("days") int days);

    List<String> lockExpiredSessions(@Param("cutoff") OffsetDateTime cutoff, @Param("limit") int limit);

    int deleteExpiredSessions(@Param("cutoff") OffsetDateTime cutoff, @Param("sessionKeys") List<String> sessionKeys);

    int deleteExpiredBlobs(@Param("cutoff") OffsetDateTime cutoff, @Param("limit") int limit);

    int deleteExpiredAudit(@Param("cutoff") OffsetDateTime cutoff, @Param("limit") int limit);
}
