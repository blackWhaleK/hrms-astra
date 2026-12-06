package com.company.hrms.astra.search.es7;

import java.util.List;

final class Es7Fields {
    static final String CHUNK_ID = "chunk_id";
    static final String DOC_ID = "doc_id";
    static final String DOC_TITLE = "doc_title";
    static final String SECTION_PATH = "section_path";
    static final String CONTENT = "content";
    static final String CATEGORY = "category";
    static final String VISIBILITY = "visibility";
    static final String VERSION = "version";
    static final String EMBEDDING = "embedding";

    static final List<String> KEYWORDS = List.of(CHUNK_ID, DOC_ID, CATEGORY, VISIBILITY, VERSION);
    static final List<String> TEXTS = List.of(DOC_TITLE, SECTION_PATH, CONTENT);
    static final List<String> CITATION_FIELDS = List.of(CHUNK_ID, DOC_ID, DOC_TITLE, SECTION_PATH,
            CONTENT, CATEGORY, VISIBILITY, VERSION);

    private Es7Fields() {
    }
}
