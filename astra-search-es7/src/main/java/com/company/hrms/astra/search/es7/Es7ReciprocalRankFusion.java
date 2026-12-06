package com.company.hrms.astra.search.es7;

import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

final class Es7ReciprocalRankFusion {
    private static final int RANK_CONSTANT = 60;
    private static final int RESULT_LIMIT = 5;

    private Es7ReciprocalRankFusion() {
    }

    static List<PolicySearchHit> rank(List<PolicyChunk> vectorHits, List<PolicyChunk> keywordHits) {
        var scores = new HashMap<String, PolicySearchHit>();
        addRanks(scores, vectorHits);
        addRanks(scores, keywordHits);
        return scores.values().stream()
                .sorted(Comparator.comparingDouble(PolicySearchHit::score).reversed()
                        .thenComparing(hit -> hit.chunk().chunkId()))
                .limit(RESULT_LIMIT)
                .toList();
    }

    private static void addRanks(Map<String, PolicySearchHit> scores, List<PolicyChunk> hits) {
        var seen = new HashSet<String>();
        for (int index = 0; index < hits.size(); index++) {
            var chunk = hits.get(index);
            if (seen.add(chunk.chunkId())) {
                double contribution = 1.0 / (RANK_CONSTANT + index + 1);
                var hit = new PolicySearchHit(chunk, contribution);
                scores.merge(chunk.chunkId(), hit,
                        (previous, next) -> new PolicySearchHit(next.chunk(), previous.score() + next.score()));
            }
        }
    }
}
