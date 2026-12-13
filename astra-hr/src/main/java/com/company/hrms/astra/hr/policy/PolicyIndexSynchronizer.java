package com.company.hrms.astra.hr.policy;

import com.company.hrms.astra.search.es7.Es7PolicySearchService;
import com.company.hrms.astra.search.es7.PolicyDocument;
import com.company.hrms.astra.store.db.DbPolicyDocuments;

import java.util.Objects;

/** 将 GaussDB 制度原文同步到 ES。可共享，重复调用会跳过已确认的文档。 */
public final class PolicyIndexSynchronizer {
    private final DbPolicyDocuments documents;
    private final Es7PolicySearchService search;
    private final PolicyChunker chunker = new PolicyChunker();

    public PolicyIndexSynchronizer(DbPolicyDocuments documents, Es7PolicySearchService search) {
        this.documents = Objects.requireNonNull(documents);
        this.search = Objects.requireNonNull(search);
    }

    public void initializeMockPolicies() {
        documents.seed(MockPolicyDocuments.documents());
        synchronizePending();
    }

    public void synchronizePending() {
        RuntimeException firstFailure = null;
        for (String docId : documents.pendingIds()) {
            try {
                synchronize(docId);
            } catch (RuntimeException cause) {
                if (firstFailure == null) {
                    firstFailure = cause;
                } else {
                    firstFailure.addSuppressed(cause);
                }
            }
        }
        if (firstFailure != null) {
            throw firstFailure;
        }
    }

    public void synchronize(String docId) {
        documents.synchronize(docId, source -> {
            var document = new PolicyDocument(source.docId(), source.title(), source.category(),
                    PolicyDocument.Visibility.valueOf(source.visibility()), source.version());
            var chunks = chunker.split(document, source.rawContent());
            search.replaceDocument(document.docId(), chunks);
            return chunks.size();
        });
    }
}
