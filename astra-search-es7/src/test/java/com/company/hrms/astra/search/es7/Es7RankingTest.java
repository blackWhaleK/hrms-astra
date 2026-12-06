package com.company.hrms.astra.search.es7;

import com.company.hrms.astra.protocol.AstraException;
import com.company.hrms.astra.protocol.ErrorCode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class Es7RankingTest {

    @Test
    void fusesRanksUsingKSixtyAndReturnsOnlyTheTopFive() {
        var both = chunk("both");
        var vector = List.of(chunk("a"), both, chunk("c"), chunk("d"), chunk("e"), chunk("f"));
        var keywords = List.of(chunk("b"), chunk("g"), both);
        var hits = Es7ReciprocalRankFusion.rank(vector, keywords);

        assertThat(hits).extracting(hit -> hit.chunk().chunkId()).containsExactly("both", "a", "b", "g", "c");
        assertThat(hits.get(0).score()).isEqualTo(1.0 / 62 + 1.0 / 63);
        assertThat(hits.get(1).score()).isEqualTo(1.0 / 61);
    }

    @Test
    void acceptsTheEs7DimensionCeilingAndRejectsInvalidConfigurations() {
        assertThat(new Es7IndexSettings(Es7IndexSettings.DEFAULT_ALIAS, 2048).physicalIndex())
                .isEqualTo("astra_policy_chunks_v1");
        assertThatThrownBy(() -> new Es7IndexSettings("test", 2049))
                .isInstanceOfSatisfying(AstraException.class,
                        failure -> assertThat(failure.code()).isEqualTo(ErrorCode.E_RELATION));
        assertThatThrownBy(() -> new Es7IndexSettings("all/*", 2)).isInstanceOf(AstraException.class);
    }

    private static PolicyChunk chunk(String id) {
        var document = new PolicyDocument("policy", "制度", "category", PolicyDocument.Visibility.ALL, "v1");
        return new PolicyChunk(id, document, "章节", "制度内容");
    }
}
