package com.company.hrms.astra.search.es7;

import com.company.hrms.astra.protocol.Actor;
import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import com.company.hrms.astra.spi.model.EmbeddingAdapter;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static com.company.hrms.astra.search.es7.PolicyDocument.Visibility.ALL;
import static com.company.hrms.astra.search.es7.PolicyDocument.Visibility.HR;
import static com.company.hrms.astra.search.es7.PolicyDocument.Visibility.MANAGER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class Es7PolicySearchTest {
    private static final String ATTENDANCE = "attendance";
    private static final String PAYROLL = "payroll";

    @Test
    void initializesTheWriteAliasAndPreservesTheExistingMappingOnRetry() {
        try (var index = new Es7TestIndex()) {
            var first = index.open();
            var second = index.open();
            assertThat(first.analyzer()).isIn("ik_max_word", "smartcn", "standard").isEqualTo(second.analyzer());
            var alias = index.client.get().uri("/_alias/{name}", index.settings.alias())
                    .retrieve().body(JsonNode.class);
            var target = alias.path(index.settings.physicalIndex()).path("aliases").path(index.settings.alias());
            assertThat(alias.size()).isEqualTo(1);
            assertThat(target.path("is_write_index").asBoolean()).isTrue();
            var mapping = index.client.get().uri("/{name}/_mapping", index.settings.physicalIndex())
                    .retrieve().body(JsonNode.class);
            var fields = mapping.path(index.settings.physicalIndex()).path("mappings").path("properties");
            assertThat(fields.at("/embedding/type").asText()).isEqualTo("dense_vector");
            assertThat(fields.at("/embedding/dims").asInt()).isEqualTo(2);
            assertThat(fields.at("/doc_title/analyzer").asText()).isEqualTo(first.analyzer());
            var differentDimensions = new Es7IndexSettings(index.settings.alias(), 4);
            assertRelation(() -> new Es7VectorStore(index.operations, differentDimensions));
        }
    }

    @Test
    void combinesVectorAndKeywordRanksAndReturnsPolicyCitation() {
        try (var index = new Es7TestIndex()) {
            var embeddings = new SearchEmbeddings();
            var service = new Es7PolicySearchService(index.open(), embeddings);
            var lexical = chunk(document("lexical", "补卡制度", ATTENDANCE, ALL), "内容甲");
            var semantic = chunk(document("semantic", "工作安排", ATTENDANCE, ALL), "语义切块");
            var shared = chunk(document("shared", "补卡", ATTENDANCE, ALL), "综合切块");
            service.indexChunks(List.of(lexical, semantic, shared));
            service.indexChunks(List.of(shared));
            assertThat(index.count()).isEqualTo(3);
            assertThat(embeddings.batches).containsExactly(
                    List.of(lexical.content(), semantic.content(), shared.content()), List.of(shared.content()));

            var hits = service.search(query(Set.of(ATTENDANCE)));
            assertThat(hits).extracting(hit -> hit.chunk().chunkId()).containsExactly("shared", "lexical", "semantic");
            assertThat(hits.get(0).chunk().document().title()).isEqualTo("补卡");
            assertThat(hits.get(0).chunk().document().version()).isEqualTo("v3");
            assertThat(hits.get(0).chunk().sectionPath()).isEqualTo("考勤 / 异常处理");
        }
    }

    @Test
    void sendsEs7MediaTypesAndDeletesOnlyTheReplacedDocument() {
        try (var index = new Es7TestIndex()) {
            var service = new Es7PolicySearchService(index.open(), text -> new float[]{1, 0});
            var first = document("first", "补卡制度", ATTENDANCE, ALL);
            var other = document("other", "考勤", ATTENDANCE, ALL);
            service.indexChunks(List.of(chunk(first, "旧内容"), chunk(other, "保留内容")));
            service.replaceDocument(first.docId(), List.of(new PolicyChunk("new", first, "申请", "补卡")));
            assertThat(service.search(query(Set.of(ATTENDANCE)))).extracting(hit -> hit.chunk().chunkId())
                    .containsExactlyInAnyOrder("new", "other");
            String json = "application/vnd.elasticsearch+json; compatible-with=7";
            assertThat(index.headers).containsEntry("_bulk.accept", json).containsEntry("_bulk", "application/x-ndjson")
                    .containsEntry("_search.accept", json).containsEntry("_search", json)
                    .containsEntry("_delete_by_query", json);
        }
    }

    @Test
    void filtersVisibilityAndCategoryBeforeBothTopTwentyWindows() {
        try (var index = new Es7TestIndex()) {
            var service = new Es7PolicySearchService(index.open(), text -> new float[]{1, 0});
            var chunks = new ArrayList<PolicyChunk>();
            for (int n = 0; n < 21; n++) {
                chunks.add(chunk(document("hr-" + n, "补卡", ATTENDANCE, HR), "补卡"));
                chunks.add(chunk(document("other-" + n, "补卡", PAYROLL, ALL), "补卡"));
            }
            chunks.add(chunk(document("manager", "补卡", ATTENDANCE, MANAGER), "补卡"));
            chunks.add(chunk(document("zz-public", "补卡", ATTENDANCE, ALL), "补卡"));
            service.indexChunks(chunks);

            var employee = service.search(query(Set.of(ATTENDANCE), "EMPLOYEE"));
            assertThat(employee).extracting(hit -> hit.chunk().chunkId()).containsExactly("zz-public");
            var manager = service.search(query(Set.of(ATTENDANCE), "MANAGER"));
            assertThat(manager).extracting(hit -> hit.chunk().chunkId()).containsExactly("manager", "zz-public");
            var hr = service.search(query(Set.of(ATTENDANCE), "HR"));
            assertThat(hr).hasSize(5).allSatisfy(hit -> {
                assertThat(hit.chunk().document().category()).isEqualTo(ATTENDANCE);
                assertThat(hit.chunk().document().visibility()).isIn(ALL, HR);
            });
            var payroll = service.search(query(Set.of(PAYROLL), "EMPLOYEE"));
            assertThat(payroll).hasSize(5).allSatisfy(hit ->
                    assertThat(hit.chunk().document().category()).isEqualTo(PAYROLL));
            assertThat(service.search(query(Set.of("unknown")))).isEmpty();
        }
    }

    @Test
    void rejectsInvalidVectorsBeforeSendingTheBatchOrScoringQuery() {
        try (var index = new Es7TestIndex()) {
            var store = index.open();
            var good = chunk(document("valid", "补卡", ATTENDANCE, ALL), "内容甲");
            var bad = chunk(document("invalid", "补卡", ATTENDANCE, ALL), "内容乙");
            var service = new Es7PolicySearchService(store, text -> text.equals(good.content())
                    ? new float[]{1, 0} : new float[]{0, 0});

            assertRelation(() -> service.indexChunks(List.of(good, bad)));
            assertThat(index.count()).isZero();
            assertRelation(() -> service.search(query(Set.of())));
            assertRelation(() -> store.search(query(Set.of()), new float[]{1}));
            assertRelation(() -> store.search(query(Set.of()), new float[]{Float.NaN, 1}));
            assertRelation(() -> store.search(query(Set.of()), new float[]{Float.POSITIVE_INFINITY, 1}));
        }
    }

    private static PolicyDocument document(String id, String title, String category, PolicyDocument.Visibility visibility) {
        return new PolicyDocument(id, title, category, visibility, "v3");
    }

    private static PolicyChunk chunk(PolicyDocument document, String content) {
        return new PolicyChunk(document.docId(), document, "考勤 / 异常处理", content);
    }

    private static PolicySearchRequest query(Set<String> categories, String... roles) {
        var actor = new Actor("rlzy-test", "测试员工", "dept", "测试部门", List.of(roles));
        return new PolicySearchRequest(actor, "补卡", categories);
    }

    private static void assertRelation(Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(AstraException.class,
                failure -> assertThat(failure.code()).isEqualTo(ErrorCode.E_RELATION));
    }

    private static final class SearchEmbeddings implements EmbeddingAdapter {
        private final List<List<String>> batches = new ArrayList<>();

        @Override
        public float[] embed(String text) {
            return switch (text) {
                case "内容甲" -> new float[]{-1, 0};
                case "综合切块" -> new float[]{1, 1};
                default -> new float[]{1, 0};
            };
        }

        @Override
        public List<float[]> embedAll(List<String> texts) {
            batches.add(List.copyOf(texts));
            return EmbeddingAdapter.super.embedAll(texts);
        }
    }
}
