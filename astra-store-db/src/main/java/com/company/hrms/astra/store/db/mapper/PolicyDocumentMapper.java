package com.company.hrms.astra.store.db.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.OffsetDateTime;
import java.util.List;

/** 制度原文和索引状态访问，索引同步由事务锁串行化。 */
@Mapper
public interface PolicyDocumentMapper {
    void lockSeed();

    void insertIfAbsent(Document document);

    List<String> pendingIds();

    Document lockPending(String docId);

    void markIndexed(@Param("docId") String docId, @Param("chunkCount") int chunkCount);

    void markFailed(String docId);

    List<Status> documents();

    Status status(String docId);

    Document document(String docId);

    int create(@Param("document") Document document, @Param("rlzyId") String rlzyId);

    int update(@Param("document") Document document, @Param("expectedVersion") String expectedVersion);

    int queue(String docId);

    List<IndexedVersion> indexedVersions(@Param("ids") List<String> ids);

    /** 管理端列表和索引状态，不携带原文。 */
    record Status(String docId, String title, String category, String visibility, String version,
                  String indexStatus, int chunkCount, OffsetDateTime updatedAt) {
    }

    /** 检索边界使用的 GaussDB 生效版本及可见级别。 */
    record IndexedVersion(String docId, String version, String visibility) {
    }

    /** 可重建 ES 索引的不可变制度文档。 */
    record Document(String docId, String title, String category, String visibility, String version, String rawContent) {
    }
}
