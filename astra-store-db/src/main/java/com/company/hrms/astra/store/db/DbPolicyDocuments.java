package com.company.hrms.astra.store.db;

import com.company.hrms.astra.store.db.mapper.PolicyDocumentMapper;
import com.company.hrms.astra.store.db.mapper.PolicyDocumentMapper.Document;
import com.company.hrms.astra.store.db.mapper.PolicyDocumentMapper.IndexedVersion;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.function.ToIntFunction;

/** 管理制度文档与索引状态，可共享。每篇文档的同步由数据库行锁保护。 */
public final class DbPolicyDocuments {
    private final PolicyDocumentMapper mapper;
    private final TransactionTemplate transactions;

    DbPolicyDocuments(PolicyDocumentMapper mapper, PlatformTransactionManager manager) {
        this.mapper = mapper;
        this.transactions = new TransactionTemplate(manager);
    }

    public void seed(List<Document> documents) {
        transactions.executeWithoutResult(transaction -> {
            mapper.lockSeed();
            documents.forEach(mapper::insertIfAbsent);
        });
    }

    public List<String> pendingIds() {
        return mapper.pendingIds();
    }

    public List<IndexedVersion> indexedVersions(List<String> ids) {
        return ids.isEmpty() ? List.of() : mapper.indexedVersions(ids);
    }

    public void synchronize(String docId, ToIntFunction<Document> index) {
        RuntimeException failure = transactions.execute(transaction -> {
            var document = mapper.lockPending(docId);
            if (document == null) {
                return null;
            }
            int chunkCount;
            try {
                chunkCount = index.applyAsInt(document);
            } catch (RuntimeException cause) {
                // 保留待重试状态，数据库诊断不记录远端响应正文。
                mapper.markFailed(docId);
                return cause;
            }
            mapper.markIndexed(docId, chunkCount);
            return null;
        });
        if (failure != null) {
            throw failure;
        }
    }
}
