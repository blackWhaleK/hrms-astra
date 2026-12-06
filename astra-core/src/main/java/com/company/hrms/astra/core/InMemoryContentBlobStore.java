package com.company.hrms.astra.core;

import com.company.hrms.astra.ledger.ContentBlob;
import com.company.hrms.astra.spi.SpiChecks;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/** 线程安全的内存内容寻址仓库，对重复内容复用同一摘要。 */
public final class InMemoryContentBlobStore implements ContentBlobStore {
    private final ConcurrentMap<String, ContentBlob> blobs = new ConcurrentHashMap<>();

    @Override
    public String put(ContentBlob blob) {
        String digest = blob.sha256();
        var previous = blobs.putIfAbsent(digest, blob);
        SpiChecks.require(previous == null || previous.kind() == blob.kind(), "contentBlob.kind");
        return digest;
    }

    @Override
    public Optional<ContentBlob> find(String digest) {
        return Optional.ofNullable(blobs.get(digest));
    }
}
