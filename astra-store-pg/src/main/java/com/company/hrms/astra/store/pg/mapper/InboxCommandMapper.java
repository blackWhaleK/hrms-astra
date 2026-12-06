package com.company.hrms.astra.store.pg.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;

/** 与账本追加共享事务的客户端命令去重接口。 */
@Mapper
public interface InboxCommandMapper {
    int insert(@Param("clientId") String clientId, @Param("commandId") String commandId,
               @Param("sessionKey") String sessionKey, @Param("acceptedAt") Instant acceptedAt);
}
