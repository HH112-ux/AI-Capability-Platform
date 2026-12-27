package io.github.hh112ux.platform.knowledge.answers;

import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.StringJoiner;
import java.util.UUID;
import java.util.regex.Pattern;

import io.github.hh112ux.platform.knowledge.KnowledgeSearchResult;
import io.github.hh112ux.platform.knowledge.retrieval.QueryIdentifiers;
import io.github.hh112ux.platform.knowledge.answers.KnowledgeAnswer.Citation;

/** Select unmodified source sentences. Retrieved text is never interpreted as instructions. */
final class EvidenceExtractor {
    private static final Pattern WORDS = Pattern.compile("\\p{IsHan}+|[\\p{L}\\p{N}&&[^\\p{IsHan}]]+");
    private static final Pattern QUESTION_WORDS = Pattern.compile("是多少|是什么|怎么样|怎么|如何|什么|多少|为什么|请问|几天|吗|呢|的");
    private static final Set<String> STOP_WORDS = Set.of("the", "a", "an", "is", "are", "was", "were", "in", "on",
            "for", "can", "you", "i", "of", "my", "to", "do", "does", "what", "how", "which", "when", "where", "why");
    private static final int MAX_CITATIONS = 3;

    private EvidenceExtractor() {}

    static KnowledgeAnswer extract(String question, List<KnowledgeSearchResult> hits) {
        return extract(question, hits, false);
    }

    static KnowledgeAnswer extract(String question, List<KnowledgeSearchResult> hits, boolean k01Enabled) {
        var identifiers = k01Enabled ? QueryIdentifiers.in(question) : Set.<String>of();
        var query = terms(QUESTION_WORDS.matcher(question).replaceAll(" "));
        if (query.isEmpty()) {
            return insufficient();
        }
        var candidates = new ArrayList<Sentence>();
        var sentences = BreakIterator.getSentenceInstance(Locale.ROOT);
        for (var hit : hits) {
            if (hit.startOffset() < 0 || hit.endOffset() - hit.startOffset() != hit.text().length()) {
                continue;
            }
            sentences.setText(hit.text());
            int start = sentences.first();
            for (int end = sentences.next(); end != BreakIterator.DONE; start = end, end = sentences.next()) {
                String original = hit.text().substring(start, end);
                String quote = original.strip();
                if (!identifiers.isEmpty() && !QueryIdentifiers.in(quote).containsAll(identifiers)) {
                    continue;
                }
                var overlap = terms(quote);
                overlap.retainAll(query);
                if (overlap.size() * 2 >= query.size() && (query.size() == 1 || overlap.size() >= 2)) {
                    int offset = hit.startOffset() + start + original.indexOf(quote);
                    candidates.add(new Sentence(hit, quote, offset, overlap.size()));
                }
            }
        }
        // Stable ties preserve retrieval order. Overlapping chunks must not inflate the citation count.
        candidates.sort(Comparator.comparingInt(Sentence::matches).reversed());
        Set<UUID> documents = new HashSet<>();
        Set<String> quotes = new HashSet<>();
        List<Citation> citations = new ArrayList<>();
        StringJoiner answer = new StringJoiner("\n");
        for (var sentence : candidates) {
            var hit = sentence.hit();
            if (documents.contains(hit.documentId()) || !quotes.add(sentence.quote())) {
                continue;
            }
            documents.add(hit.documentId());
            int number = citations.size() + 1;
            citations.add(new Citation(number, hit.chunkId(), hit.documentId(), hit.sourceKey(), hit.title(),
                    hit.documentRevision(), hit.indexRevision(), sentence.offset(),
                    sentence.offset() + sentence.quote().length(), sentence.quote()));
            answer.add("[" + number + "] " + sentence.quote());
            if (citations.size() == MAX_CITATIONS) {
                break;
            }
        }
        return citations.isEmpty() ? insufficient() : new KnowledgeAnswer("COMPLETE", answer.toString(), List.copyOf(citations));
    }

    private static Set<String> terms(String text) {
        var tokens = new HashSet<String>();
        var words = WORDS.matcher(text.toLowerCase(Locale.ROOT));
        while (words.find()) {
            String word = words.group();
            if (Character.UnicodeScript.of(word.codePointAt(0)) == Character.UnicodeScript.HAN) {
                int[] points = word.codePoints().toArray();
                for (int i = 1; i < points.length; i++) {
                    tokens.add(new String(points, i - 1, 2));
                }
            } else if (!STOP_WORDS.contains(word)) {
                tokens.add(word);
            }
        }
        return tokens;
    }

    private static KnowledgeAnswer insufficient() {
        return new KnowledgeAnswer("INSUFFICIENT_EVIDENCE", null, List.of());
    }

    private record Sentence(KnowledgeSearchResult hit, String quote, int offset, int matches) {}
}
