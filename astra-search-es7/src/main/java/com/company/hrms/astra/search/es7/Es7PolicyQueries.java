package com.company.hrms.astra.search.es7;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;

import com.fasterxml.jackson.databind.json.JsonMapper;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.elasticsearch.core.query.FetchSourceFilterBuilder;
import org.springframework.data.elasticsearch.core.query.StringQuery;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.company.hrms.astra.search.es7.Es7Fields.*;
import static com.company.hrms.astra.search.es7.PolicyDocument.Visibility;

final class Es7PolicyQueries {
    static final int HYBRID_RECALL_SIZE = 20;
    private static final int TITLE_PHRASE_BOOST = 6;
    private static final int SECTION_PHRASE_BOOST = 4;
    private static final int CONTENT_PHRASE_BOOST = 2;
    private static final List<String> BM25_FIELDS = List.of(DOC_TITLE + "^3", SECTION_PATH + "^2", CONTENT + "^1");
    private static final JsonMapper JSON = new JsonMapper();
    private static final String COSINE_SCORE = "doc['embedding'].magnitude == 0 ? 0.0 : "
            + "cosineSimilarity(params.query_vector, '" + EMBEDDING + "') + 1.0";

    private Es7PolicyQueries() {
    }

    static StringQuery vector(Access access, float[] vector) {
        var filters = access.clauses();
        filters.add(Map.of("exists", Map.of("field", EMBEDDING)));
        var script = Map.of("source", COSINE_SCORE, "params", Map.of("query_vector", vector));
        // 先裁剪文档，再计算向量相似度，避免受限内容挤占召回窗口。
        return search(Map.of("script_score", Map.of("query", Map.of("bool", Map.of("filter", filters)),
                "script", script)), HYBRID_RECALL_SIZE);
    }

    static StringQuery keywords(Access access, String text, int size) {
        var match = Map.of("multi_match", Map.of("query", text, "fields", BM25_FIELDS));
        // 短语只影响已通过权限、分类和关键词筛选的命中，不排除零散词匹配。
        var phrases = List.of(phrase(DOC_TITLE, text, TITLE_PHRASE_BOOST),
                phrase(SECTION_PATH, text, SECTION_PHRASE_BOOST), phrase(CONTENT, text, CONTENT_PHRASE_BOOST));
        return search(Map.of("bool", Map.of("filter", access.clauses(), "must", List.of(match),
                "should", phrases)), size);
    }

    private static Map<String, Object> phrase(String field, String text, int boost) {
        return Map.of("match_phrase", Map.of(field, Map.of("query", text, "boost", boost)));
    }

    static StringQuery document(String id) {
        return new StringQuery(JSON.valueToTree(Map.of("term", Map.of(DOC_ID, id))).toString());
    }

    private static StringQuery search(Map<String, Object> query, int size) {
        var order = Sort.by(Sort.Order.desc("_score"), Sort.Order.asc(CHUNK_ID));
        var request = new StringQuery(JSON.valueToTree(query).toString(), PageRequest.ofSize(size), order);
        request.addSourceFilter(new FetchSourceFilterBuilder().withIncludes(CITATION_FIELDS.toArray(String[]::new)).build());
        return request;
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
