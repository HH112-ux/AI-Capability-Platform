package io.github.hh112ux.platform.knowledge.retrieval;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import io.github.hh112ux.platform.knowledge.KnowledgeSearchResult;

final class HybridReranker {
    private static final double RRF_K = 60;

    private HybridReranker() {}

    static List<KnowledgeSearchResult> rank(String query, List<String> terms, int limit,
                                             List<KnowledgeSearchResult> lexical, List<KnowledgeSearchResult> semantic) {
        var hits = new HashMap<UUID, KnowledgeSearchResult>();
        var scores = new HashMap<UUID, Double>();
        for (var branch : List.of(lexical, semantic)) {
            int rank = 0;
            for (var hit : branch) {
                hits.putIfAbsent(hit.chunkId(), hit);
                scores.merge(hit.chunkId(), 1.0 / (RRF_K + (++rank)), Double::sum);
            }
        }

        // Rerank the union, boosting exact phrases, query coverage and relevant titles.
        String phrase = query.toLowerCase(Locale.ROOT).strip();
        var ranked = new ArrayList<KnowledgeSearchResult>();
        for (var hit : hits.values()) {
            String text = hit.text().toLowerCase(Locale.ROOT);
            String title = hit.title().toLowerCase(Locale.ROOT);
            double score = (RRF_K + 1) * scores.get(hit.chunkId());
            score += text.contains(phrase) ? 0.5 : 0;
            if (!terms.isEmpty()) {
                score += 0.4 * terms.stream().filter(text::contains).count() / terms.size();
                score += 0.1 * terms.stream().filter(title::contains).count() / terms.size();
            }
            ranked.add(new KnowledgeSearchResult(hit.chunkId(), hit.documentId(), hit.sourceKey(), hit.title(),
                    hit.documentRevision(), hit.indexRevision(), hit.text(), hit.startOffset(), hit.endOffset(), score));
        }
        ranked.sort(Comparator.comparingDouble(KnowledgeSearchResult::score).reversed()
                .thenComparing(KnowledgeSearchResult::sourceKey).thenComparingInt(KnowledgeSearchResult::startOffset));
        return ranked.stream().limit(limit).toList();
    }
}
