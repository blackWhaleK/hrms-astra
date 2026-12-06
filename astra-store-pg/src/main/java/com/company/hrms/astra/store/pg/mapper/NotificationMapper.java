package com.company.hrms.astra.store.pg.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 将通知交给当前 PostgreSQL 事务，由数据库在提交后分发。 */
@Mapper
public interface NotificationMapper {
    int notify(@Param("payload") String payload);
}
