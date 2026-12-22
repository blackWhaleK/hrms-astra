package com.company.hrms.astra.server.admin;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.store.db.DbExtensionCatalog;
import com.company.hrms.astra.store.db.DbExtensionCatalog.ConfigType;
import com.company.hrms.astra.store.db.DbExtensionCatalog.Publication;
import com.company.hrms.astra.store.db.mapper.AdminCatalogMapper;
import com.company.hrms.astra.store.db.mapper.AdminCatalogMapper.DraftEdit;
import com.company.hrms.astra.store.db.mapper.AdminCatalogMapper.Entry;
import com.company.hrms.astra.store.db.mapper.AdminCatalogMapper.NewDraft;
import com.company.hrms.astra.store.db.mapper.AdminCatalogMapper.RevisionInfo;
import com.company.hrms.astra.store.db.mapper.ApprovalMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;

/** 管理目录的事务边界。草稿、修订指针及允许披露的审计字段原子提交。 */
@Service
public final class AdminCatalog {
    public static final String MISSING = "missingAdminResource";
    public static final String STALE = "staleAdminDraft";
    private static final int MAX_NAME_LENGTH = 128;
    private static final int MAX_CHANGELOG_LENGTH = 512;
    private static final String RESERVED_AGENT_PREFIX = "astra.";
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]{0,63}");
    private final AdminCatalogMapper catalog;
    private final DbExtensionCatalog store;
    private final ApprovalMapper audit;

    public AdminCatalog(AdminCatalogMapper catalog, DbExtensionCatalog store, ApprovalMapper audit) {
        this.catalog = catalog;
        this.store = store;
        this.audit = audit;
    }

    List<Entry> entries(ConfigType type) {
        return catalog.entries(type);
    }

    Entry entry(ConfigType type, String id) {
        return Optional.ofNullable(catalog.entry(type, id)).orElseThrow(AdminCatalog::missing);
    }

    List<RevisionInfo> revisions(ConfigType type, String id) {
        entry(type, id);
        return catalog.revisions(type, id);
    }

    Entry create(ConfigType type, NewDraft draft) {
        SpiChecks.require(draft.id() != null && ID.matcher(draft.id()).matches(), "id");
        // 历史桥接会话和升级审计沿用系统标识，禁止业务场景与其共用身份。
        if (type == ConfigType.AGENT) {
            SpiChecks.require(!draft.id().startsWith(RESERVED_AGENT_PREFIX), "agentId");
        }
        text(draft.name(), MAX_NAME_LENGTH, "name");
        return store.inApprovalConfigurationTransaction(() -> {
            if (catalog.entry(type, draft.id()) != null || catalog.create(type, draft) != 1) {
                throw new AstraException(ErrorCode.E_VERIFICATION_REQUIRED, "目录标识已存在");
            }
            record(draft.rlzyId(), "CREATE", target(type), draft.id(), JsonNodeFactory.instance.objectNode());
            return entry(type, draft.id());
        });
    }

    Entry save(ConfigType type, DraftEdit edit) {
        return store.inApprovalConfigurationTransaction(() -> {
            var row = entry(type, edit.id());
            verifyVersion(row, edit.expectedUpdatedAt());
            if (catalog.save(type, edit) != 1) {
                throw stale();
            }
            record(edit.rlzyId(), "SAVE_DRAFT", target(type), edit.id(), JsonNodeFactory.instance.objectNode());
            return entry(type, edit.id());
        });
    }

    Entry publish(ConfigType type, String id, Publish request, String rlzyId, Function<PublicationDraft, Integer> operation) {
        text(request.changelog(), MAX_CHANGELOG_LENGTH, "changelog");
        return store.inApprovalConfigurationTransaction(() -> {
            var row = entry(type, id);
            verifyVersion(row, request.expectedUpdatedAt());
            SpiChecks.require(row.draft() != null, "draft");
            int revision = operation.apply(new PublicationDraft(row, new Publication(rlzyId, request.changelog())));
            record(rlzyId, "PUBLISH", target(type), id, JsonNodeFactory.instance.objectNode().put("revision", revision));
            return entry(type, id);
        });
    }

    Entry change(ConfigType type, Change command, Runnable operation) {
        return store.inApprovalConfigurationTransaction(() -> {
            var row = entry(type, command.id());
            verifyVersion(row, command.expectedUpdatedAt());
            operation.run();
            record(command.rlzyId(), command.action(), target(type), command.id(), command.detail());
            return entry(type, command.id());
        });
    }

    void record(String rlzyId, String action, String type, String id, JsonNode detail) {
        audit.audit(new ApprovalMapper.AuditChange(rlzyId, action, type, id, detail));
    }

    private static String target(ConfigType type) {
        return switch (type) {
            case AGENT -> "agent";
            case SKILL -> "skill";
            case TOOL -> "declarative_tool";
        };
    }

    static void text(String value, int length, String field) {
        SpiChecks.require(SpiChecks.hasText(value) && value.length() <= length && value.indexOf(0) < 0, field);
    }

    static void verifyVersion(Entry row, Instant expectedUpdatedAt) {
        SpiChecks.require(expectedUpdatedAt != null, "expectedUpdatedAt");
        if (!expectedUpdatedAt.equals(row.updatedAt())) {
            throw stale();
        }
    }

    static AstraException missing() {
        return new AstraException(ErrorCode.E_RELATION, "管理资源不存在", Map.of(MISSING, true));
    }

    private static AstraException stale() {
        return new AstraException(ErrorCode.E_VERIFICATION_REQUIRED, "配置已更新，请刷新后重试", Map.of(STALE, true));
    }

    /** 对应已保存草稿的发布令牌与说明。 */
    public record Publish(Instant expectedUpdatedAt, String changelog) {
    }

    /** 切换开关时要求显式传递新值和读取时的令牌。 */
    public record Toggle(Instant expectedUpdatedAt, Boolean enabled) {
    }

    /** 回滚到该资源下的已发布修订。 */
    public record Rollback(Instant expectedUpdatedAt, int revision) {
    }

    /** 审计及并发校验所需的安全配置元数据。 */
    record Change(String id, Instant expectedUpdatedAt, String rlzyId, String action, JsonNode detail) {
    }

    /** 事务内读到的草稿与可信发布人。 */
    record PublicationDraft(Entry entry, Publication publication) {
    }

    /** 前端行级 Diff 所需的两个原始修订。 */
    public record Diff<T>(T from, T to) {
    }
}
