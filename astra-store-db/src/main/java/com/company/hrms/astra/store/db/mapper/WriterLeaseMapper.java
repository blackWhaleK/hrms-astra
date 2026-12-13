package com.company.hrms.astra.store.db.mapper;

import com.company.hrms.astra.store.db.WriterLease;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.Optional;

/** 写租约接口，数据库在持锁状态下用时钟和代际判断令牌是否有效。 */
@Mapper
public interface WriterLeaseMapper {
    Optional<WriterLease> lock(String sessionKey);

    int create(@Param("sessionKey") String sessionKey, @Param("holderPod") String holderPod,
               @Param("ttlMillis") long ttlMillis);

    int acquire(@Param("sessionKey") String sessionKey, @Param("holderPod") String holderPod,
                                  @Param("ttlMillis") long ttlMillis);

    int renew(@Param("lease") WriterLease lease, @Param("ttlMillis") long ttlMillis);

    int release(WriterLease lease);

    boolean lockAndCheck(WriterLease lease);
}
