package com.company.hrms.astra.store.db;

import com.company.hrms.astra.core.ContentBlobStore;
import com.company.hrms.astra.ledger.ContentBlob;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.protocol.JcsCanonicalizer;
import com.company.hrms.astra.protocol.Sha256;
import com.company.hrms.astra.store.db.mapper.ContentBlobMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;

/** 通过规范化 JSON 摘要对内容快照去重，并用数据库时间记录最近复用。 */
public final class DbContentBlobStore implements ContentBlobStore {
    private final ContentBlobMapper mapper;

    private final TransactionTemplate transaction;

    public DbContentBlobStore(ContentBlobMapper mapper, PlatformTransactionManager manager) {
        transaction = new TransactionTemplate(manager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
        this.mapper = mapper;
    }

    @Override
    public String put(ContentBlob blob) {
        byte[] bytes = JcsCanonicalizer.canonicalize(blob.payload());
        String digest = Sha256.hex(bytes);
        try {
            transaction.executeWithoutResult(status -> {
                if (mapper.touch(digest, blob.kind()) == 0) {
                    mapper.insert(digest, blob.kind(), new String(bytes, StandardCharsets.UTF_8));
                }
            });
        } catch (DuplicateKeyException concurrentInsert) {
            if (mapper.touch(digest, blob.kind()) != 1) {
                throw new AstraException(ErrorCode.E_RELATION, "同一内容摘要的 kind 不一致", Map.of(), concurrentInsert);
            }
        }
        return digest;
    }

    @Override
    public Optional<ContentBlob> find(String digest) {
        DbValues.require(Sha256.isValidHex(digest), "内容摘要格式无效");
        return DbValues.executeMapper(() -> mapper.find(digest)).map(blob -> validate(digest, blob));
    }

    private static ContentBlob validate(String digest, ContentBlob blob) {
        if (!Sha256.constantTimeEquals(digest, blob.sha256())) {
            throw new AstraException(ErrorCode.E_LEDGER_INTEGRITY, "内容快照摘要不一致");
        }
        return blob;
    }
}
