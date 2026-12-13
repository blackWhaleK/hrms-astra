package com.company.hrms.astra.server.admin;

import com.company.hrms.astra.hr.policy.PolicyChunker;
import com.company.hrms.astra.hr.policy.PolicyIndexSynchronizer;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.search.es7.PolicyDocument;
import com.company.hrms.astra.search.es7.PolicyDocument.Visibility;
import com.company.hrms.astra.spi.SpiChecks;
import com.company.hrms.astra.store.db.DbExtensionCatalog;
import com.company.hrms.astra.store.db.mapper.PolicyDocumentMapper;
import com.company.hrms.astra.store.db.mapper.PolicyDocumentMapper.Document;
import com.company.hrms.astra.store.db.mapper.PolicyDocumentMapper.Status;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import static com.company.hrms.astra.server.identity.RlzyIdentityFilter.requireIdentity;

/** GaussDB 保存制度原文与审计，ES 同步由提交后的独立事务执行。 */
@RestController
@RequestMapping("/api/v1/admin/policy-documents")
public final class AdminPolicyController {
    private static final Pattern DOC_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]{0,63}");
    private static final int MAX_TITLE = 256;
    private static final int MAX_CATEGORY = 64;
    private static final int MAX_CONTENT = 128 * 1024;
    private static final String TARGET_TYPE = "policy_document";
    private final PolicyDocumentMapper documents;
    private final ObjectProvider<PolicyIndexSynchronizer> synchronizer;
    private final AdminCatalog admin;
    private final DbExtensionCatalog transactions;

    public AdminPolicyController(PolicyDocumentMapper documents, ObjectProvider<PolicyIndexSynchronizer> synchronizer,
                                 AdminCatalog admin, DbExtensionCatalog transactions) {
        this.documents = documents;
        this.synchronizer = synchronizer;
        this.admin = admin;
        this.transactions = transactions;
    }

    @GetMapping
    public List<Status> list() {
        return documents.documents();
    }

    @GetMapping("/{id}")
    public Document get(@PathVariable String id) {
        return Optional.ofNullable(documents.document(id)).orElseThrow(AdminCatalog::missing);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Status create(@RequestBody Edit input, HttpServletRequest request) {
        var document = input.document(input.docId());
        String rlzyId = requireIdentity(request).actor().rlzyId();
        transactions.inApprovalConfigurationTransaction(() -> {
            if (documents.create(document, rlzyId) != 1) {
                throw new AstraException(ErrorCode.E_VERIFICATION_REQUIRED, "制度标识已存在");
            }
            audit(rlzyId, "CREATE", document);
            return null;
        });
        return synchronize(document.docId());
    }

    @PutMapping("/{id}")
    public Status update(@PathVariable String id, @RequestBody Edit input, HttpServletRequest request) {
        SpiChecks.require(input.docId() == null || id.equals(input.docId()), "docId");
        AdminCatalog.text(input.expectedVersion(), 32, "expectedVersion");
        var document = input.document(id);
        String rlzyId = requireIdentity(request).actor().rlzyId();
        transactions.inTransaction(() -> {
            get(id);
            if (documents.update(document, input.expectedVersion()) != 1) {
                throw new AstraException(ErrorCode.E_VERIFICATION_REQUIRED, "制度版本已变化");
            }
            audit(rlzyId, "UPDATE", document);
            return null;
        });
        return synchronize(id);
    }

    @PostMapping("/{id}/reindex")
    public Status reindex(@PathVariable String id, HttpServletRequest request) {
        String rlzyId = requireIdentity(request).actor().rlzyId();
        transactions.inTransaction(() -> {
            if (documents.queue(id) != 1) {
                throw AdminCatalog.missing();
            }
            audit(rlzyId, "REINDEX", get(id));
            return null;
        });
        return synchronize(id);
    }

    private void audit(String rlzyId, String action, Document document) {
        admin.record(rlzyId, action, TARGET_TYPE, document.docId(), JsonNodeFactory.instance.objectNode()
                .put("version", document.version()).put("visibility", document.visibility()));
    }

    private Status synchronize(String id) {
        var index = synchronizer.getIfAvailable();
        if (index != null) {
            try {
                index.synchronize(id);
            } catch (RuntimeException cause) {
                var status = documents.status(id);
                if (status != null && "FAILED".equals(status.indexStatus())) {
                    // 索引器已持久化可重试失败，响应只返回状态，不传播上游正文。
                    return status;
                }
                throw cause;
            }
        }
        return Optional.ofNullable(documents.status(id)).orElseThrow(AdminCatalog::missing);
    }

    /** 文本文件或编辑器提交的制度原文，修改时提供打开编辑器时的版本。 */
    public record Edit(String docId, String title, String category, Visibility visibility, String rawContent,
                       String expectedVersion) {
        Document document(String id) {
            SpiChecks.require(id != null && DOC_ID.matcher(id).matches() && visibility != null, "policy");
            AdminCatalog.text(title, MAX_TITLE, "title");
            AdminCatalog.text(category, MAX_CATEGORY, "category");
            AdminCatalog.text(rawContent, MAX_CONTENT, "rawContent");
            // 每次编辑生成新版本，排序晚到的旧检索结果不能伪装成当前文档。
            String version = UUID.randomUUID().toString().replace("-", "");
            new PolicyChunker().split(new PolicyDocument(id, title, category, visibility, version), rawContent);
            return new Document(id, title, category, visibility.name(), version, rawContent);
        }
    }
}
