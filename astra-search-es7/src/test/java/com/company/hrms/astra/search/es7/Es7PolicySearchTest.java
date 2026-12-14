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
    void bm25BoostsContiguousPhrasesAndBreaksScoreTiesByChunkId() {
        try (var index = new Es7TestIndex()) {
            var service = new Es7PolicySearchService(index.open());
            var doc = document("leave", "休假", ATTENDANCE, ALL);
            var chunks = new ArrayList<PolicyChunk>();
            // 相同词频、相同长度，连续短语的标识排在最后，排除词频与标识排序的干扰。
            chunks.add(new PolicyChunk("z", doc, "流程", "annual leave request"));
            for (int n = 6; n >= 1; n--) {
                chunks.add(new PolicyChunk("a" + n, doc, "流程", "annual request leave"));
            }
            service.indexChunks(chunks);
            var actor = query(Set.of(), "EMPLOYEE").actor();
            var hits = service.search(new PolicySearchRequest(actor, "annual leave", Set.of(ATTENDANCE)));
            assertThat(hits).extracting(hit -> hit.chunk().chunkId()).containsExactly("z", "a1", "a2", "a3", "a4");
            assertThat(hits.get(0).score()).isGreaterThan(hits.get(1).score());
            assertThat(hits.get(1).score()).isEqualTo(hits.get(2).score());
            assertThat(index.source("z").has("embedding")).isFalse();
            assertThat(service.search(new PolicySearchRequest(actor, "unrelated", Set.of()))).isEmpty();
        }
    }

    @Test
    void replacesTextOnlyChunksThenReindexesInPlaceForHybridRecall() {
        try (var index = new Es7TestIndex()) {
            var bm25 = new Es7PolicySearchService(index.open());
            var doc = document("policy", "工作安排", ATTENDANCE, ALL);
            var semantic = chunk(doc, "语义切块");
            var lexical = chunk(document("lexical", "补卡", ATTENDANCE, ALL), "考勤制度");
            bm25.indexChunks(List.of(new PolicyChunk("old", doc, "旧版", "补卡"), lexical));
            bm25.replaceDocument(doc.docId(), List.of(semantic));
            assertThat(index.count()).isEqualTo(2);
            assertThat(index.source("policy").has("embedding")).isFalse();
            var request = query(Set.of(ATTENDANCE), "EMPLOYEE");
            assertThat(bm25.search(request)).extracting(PolicySearchHit::chunk).containsExactly(lexical);

            var hybrid = new Es7PolicySearchService(index.open(), new SearchEmbeddings());
            // 尚未重索引的文档只能走关键词路，不能进入余弦脚本。
            assertThat(hybrid.search(request)).extracting(PolicySearchHit::chunk).containsExactly(lexical);
            hybrid.replaceDocument(doc.docId(), List.of(semantic));
            assertThat(index.source("policy").path("embedding").size()).isEqualTo(2);
            assertThat(hybrid.search(request)).extracting(PolicySearchHit::chunk)
                    .containsExactlyInAnyOrder(lexical, semantic);
            bm25.indexChunks(List.of(semantic));
            assertThat(index.source("policy").has("embedding")).isFalse();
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
            verifyAccess(service);
        }
    }

    @Test
    void filtersVisibilityAndCategoryBeforeBm25TopFive() {
        try (var index = new Es7TestIndex()) {
            verifyAccess(new Es7PolicySearchService(index.open()));
        }
    }

    private static void verifyAccess(Es7PolicySearchService service) {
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

    @Test
    void rejectsOutOfScopeResponsesEvenIfTheServerIgnoredTheFilters() {
        var access = Es7PolicyQueries.Access.from(query(Set.of(ATTENDANCE), "EMPLOYEE"));
        assertThatThrownBy(() -> access.requireVisible(HR.name(), ATTENDANCE))
                .isInstanceOfSatisfying(AstraException.class, error -> assertThat(error.code()).isEqualTo(ErrorCode.E_DATA_SCOPE));
        assertThatThrownBy(() -> access.requireVisible(ALL.name(), PAYROLL))
                .isInstanceOfSatisfying(AstraException.class, error -> assertThat(error.code()).isEqualTo(ErrorCode.E_DATA_SCOPE));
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
            service.indexChunks(List.of(good));
            var replacement = new PolicyChunk("new", good.document(), "变更", bad.content());
            assertRelation(() -> service.replaceDocument(good.document().docId(), List.of(replacement)));
            assertThat(index.source(good.chunkId()).path("content").asText()).isEqualTo(good.content());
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
