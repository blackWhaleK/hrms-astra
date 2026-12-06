package com.company.hrms.astra.search.es7;

import com.company.hrms.astra.spi.SpiChecks;

/** 制度文档的不可变索引元数据，由制度发布者提供。 */
public record PolicyDocument(String docId, String title, String category, Visibility visibility, String version) {
    public PolicyDocument {
        SpiChecks.text(docId, "docId");
        SpiChecks.text(title, "title");
        SpiChecks.text(category, "category");
        SpiChecks.require(visibility != null, "visibility");
        SpiChecks.text(version, "version");
    }

    /** 与制度文档表一致的可见范围。 */
    public enum Visibility {
        ALL, MANAGER, HR
    }
}
