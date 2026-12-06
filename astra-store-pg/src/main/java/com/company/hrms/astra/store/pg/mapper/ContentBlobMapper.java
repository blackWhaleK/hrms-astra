package com.company.hrms.astra.store.pg.mapper;

import com.company.hrms.astra.ledger.ContentBlob;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.Optional;

/** 内容寻址快照接口，按摘要去重并记录最后复用时间。 */
@Mapper
public interface ContentBlobMapper {
    int upsert(@Param("digest") String digest, @Param("kind") ContentBlob.Kind kind,
               @Param("canonicalJson") String canonicalJson);

    Optional<ContentBlob> find(@Param("digest") String digest);
}
