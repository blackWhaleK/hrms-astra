package com.company.hrms.astra.store.pg.mapper;

import com.company.hrms.astra.ledger.DecisionSnapshot;
import org.apache.ibatis.annotations.Mapper;

/** 审批查询投影接口，使用受会话约束的单调修订更新。 */
@Mapper
public interface DecisionIndexMapper {
    int upsert(DecisionSnapshot decision);
}
