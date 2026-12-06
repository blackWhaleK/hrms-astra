package com.company.hrms.astra.store.pg.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/** 制度原文和索引状态访问，索引同步由事务锁串行化。 */
@Mapper
public interface PolicyDocumentMapper {
    void insertIfAbsent(Document document);

    List<String> pendingIds();

    Document lockPending(String docId);

    void markIndexed(@Param("docId") String docId, @Param("chunkCount") int chunkCount);

    void markFailed(String docId);

    /** 可重建 ES 索引的不可变制度文档。 */
    record Document(String docId, String title, String category, String visibility, String version, String rawContent) {
    }
}
