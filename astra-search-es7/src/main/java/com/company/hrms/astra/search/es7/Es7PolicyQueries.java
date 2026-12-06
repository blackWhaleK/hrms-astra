package com.company.hrms.astra.search.es7;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.company.hrms.astra.search.es7.Es7Fields.*;
import static com.company.hrms.astra.search.es7.PolicyDocument.Visibility;

final class Es7PolicyQueries {
    private static final int RECALL_SIZE = 20;
    private static final List<String> BM25_FIELDS = List.of(DOC_TITLE + "^3", SECTION_PATH + "^2", CONTENT + "^1");
    private static final String COSINE_SCORE = "cosineSimilarity(params.query_vector, '" + EMBEDDING + "') + 1.0";

    private Es7PolicyQueries() {
    }

    static Map<String, Object> vector(Access access, float[] vector) {
        var filters = access.clauses();
        filters.add(Map.of("exists", Map.of("field", EMBEDDING)));
        var script = Map.of("source", COSINE_SCORE, "params", Map.of("query_vector", vector));
        // 先裁剪文档，再计算向量相似度，避免受限内容挤占召回窗口。
        return search(Map.of("script_score", Map.of("query", Map.of("bool", Map.of("filter", filters)),
                "script", script)));
    }

    static Map<String, Object> keywords(Access access, String text) {
        var match = Map.of("multi_match", Map.of("query", text, "fields", BM25_FIELDS));
        return search(Map.of("bool", Map.of("filter", access.clauses(), "must", List.of(match))));
    }

    private static Map<String, Object> search(Map<String, Object> query) {
        return Map.of("size", RECALL_SIZE, "query", query, "_source", CITATION_FIELDS,
                "sort", List.of(Map.of("_score", "desc"), Map.of(CHUNK_ID, "asc")));
    }

    record Access(Set<Visibility> visibility, Set<String> categories) {
        Access {
            visibility = Set.copyOf(visibility);
            categories = Set.copyOf(categories);
        }

        static Access from(PolicySearchRequest request) {
            var allowed = EnumSet.of(Visibility.ALL);
            var roles = request.actor().roles();
            if (roles.contains("MANAGER") || roles.contains("ADMIN")) {
                allowed.add(Visibility.MANAGER);
            }
            if (roles.contains("HR") || roles.contains("HRBP") || roles.contains("ADMIN")) {
                allowed.add(Visibility.HR);
            }
            return new Access(allowed, request.categories());
        }

        List<Map<String, Object>> clauses() {
            var filters = new ArrayList<Map<String, Object>>();
            filters.add(Map.of("terms", Map.of(VISIBILITY, visibility.stream().map(Visibility::name).sorted().toList())));
            if (!categories.isEmpty()) {
                filters.add(Map.of("terms", Map.of(CATEGORY, categories)));
            }
            return filters;
        }

        void requireVisible(String scope, String category) {
            // 响应也按同一身份复核，别名或远端响应异常时整次查询拒绝披露。
            if (visibility.stream().noneMatch(value -> value.name().equals(scope))
                    || !categories.isEmpty() && !categories.contains(category)) {
                throw new AstraException(ErrorCode.E_DATA_SCOPE, "ES7 返回了超出检索范围的制度切块");
            }
        }
    }
}
