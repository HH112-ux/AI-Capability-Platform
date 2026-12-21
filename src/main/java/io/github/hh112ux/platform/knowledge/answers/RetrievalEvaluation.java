package io.github.hh112ux.platform.knowledge.answers;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import io.github.hh112ux.platform.knowledge.KnowledgeSearchResult;

public record RetrievalEvaluation(long indexRevision, int topK, double recallAtK, double mrrAtK,
                                  double hitRateAtK, double emptyResultRate, List<SampleResult> results) {
    public record SampleResult(int retrievedChunks, int expectedSources, int matchedSources,
                               Integer firstRelevantRank, double recallAtK, double reciprocalRank) {
    }

    // Count a source once, but keep the rank of the actual retrieved chunk for MRR.
    static SampleResult score(Set<String> expected, List<KnowledgeSearchResult> hits) {
        Set<String> matched = new HashSet<>();
        Integer rank = null;
        for (int i = 0; i < hits.size(); i++) {
            String source = hits.get(i).sourceKey();
            if (expected.contains(source)) {
                matched.add(source);
                if (rank == null) {
                    rank = i + 1;
                }
            }
        }
        return new SampleResult(hits.size(), expected.size(), matched.size(), rank,
                (double) matched.size() / expected.size(), rank == null ? 0 : 1.0 / rank);
    }

    static RetrievalEvaluation summarize(long indexRevision, int topK, List<SampleResult> results) {
        double n = results.size();
        return new RetrievalEvaluation(indexRevision, topK,
                results.stream().mapToDouble(SampleResult::recallAtK).average().orElseThrow(),
                results.stream().mapToDouble(SampleResult::reciprocalRank).average().orElseThrow(),
                results.stream().filter(row -> row.firstRelevantRank() != null).count() / n,
                results.stream().filter(row -> row.retrievedChunks() == 0).count() / n,
                List.copyOf(results));
    }
}
