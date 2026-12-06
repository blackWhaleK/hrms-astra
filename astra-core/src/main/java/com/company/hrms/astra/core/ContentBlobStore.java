package com.company.hrms.astra.core;

import com.company.hrms.astra.ledger.ContentBlob;

import java.util.Optional;

/** 渲染后的提示词和工具 Schema 的内容寻址存储端口。 */
public interface ContentBlobStore {
    String put(ContentBlob blob);

    Optional<ContentBlob> find(String digest);
}
