package com.company.hrms.astra.store.db.mapper;

import com.company.hrms.astra.store.db.DbExtensionCatalog.ConfigType;
import com.fasterxml.jackson.databind.JsonNode;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.List;

/** 管理目录的主表、草稿及发布历史查询。运行时仍通过精确修订目录读取。 */
@Mapper
public interface AdminCatalogMapper {
    List<Entry> entries(@Param("type") ConfigType type);

    Entry entry(@Param("type") ConfigType type, @Param("id") String id);

    int create(@Param("type") ConfigType type, @Param("draft") NewDraft draft);

    int save(@Param("type") ConfigType type, @Param("edit") DraftEdit edit);

    int setSkillEnabled(@Param("id") String id, @Param("enabled") boolean enabled, @Param("rlzyId") String rlzyId);

    List<RevisionInfo> revisions(@Param("type") ConfigType type, @Param("id") String id);

    /** 由请求身份与配置头构造的未发布草稿。 */
    record NewDraft(String id, String name, String description, List<String> allowedRoles, JsonNode content, String rlzyId) {
    }

    /** 草稿更新与数据库时间令牌。 */
    record DraftEdit(String id, JsonNode content, Instant expectedUpdatedAt, String rlzyId) {
    }

    /** 三类版本目录共用的管理端状态。 */
    record Entry(String id, String name, String description, List<String> allowedRoles, int activeRevision,
                 boolean enabled, JsonNode draft, Instant updatedAt, String sourceType) {
        public Entry {
            description = description == null ? "" : description;
        }
    }

    /** 不含正文的修订发布记录。 */
    record RevisionInfo(int revision, String changelog, String publishedBy, Instant publishedAt) {
        public RevisionInfo {
            changelog = changelog == null ? "" : changelog;
        }
    }
}
