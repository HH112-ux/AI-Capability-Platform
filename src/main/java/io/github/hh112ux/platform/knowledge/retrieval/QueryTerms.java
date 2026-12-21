package io.github.hh112ux.platform.knowledge.retrieval;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

final class QueryTerms {

    private static final Pattern WORD = Pattern.compile("\\p{IsHan}+|[\\p{L}\\p{N}&&[^\\p{IsHan}]]+");
    private static final Set<String> STOP = Set.of("a", "an", "the", "is", "are", "to", "and", "in", "of",
            "what", "when", "how", "can", "do", "does", "什么", "如何", "多少", "是多", "是否", "的是", "可以");

    private QueryTerms() {}

    static List<String> terms(String text, int limit) {
        var tokens = new LinkedHashSet<String>();
        var matcher = WORD.matcher(text.toLowerCase(Locale.ROOT));
        while (matcher.find() && tokens.size() < limit) {
            String word = matcher.group();
            if (Character.UnicodeScript.of(word.codePointAt(0)) == Character.UnicodeScript.HAN
                    && word.codePointCount(0, word.length()) > 1) {
                int[] codePoints = word.codePoints().toArray();
                for (int i = 0; i < codePoints.length - 1 && tokens.size() < limit; i++) {
                    add(tokens, new String(codePoints, i, 2));
                }
            } else {
                add(tokens, word);
            }
        }
        return List.copyOf(tokens);
    }

    private static void add(Set<String> tokens, String word) {
        if (!STOP.contains(word) && word.length() <= 128) {
            tokens.add(word);
        }
    }
}
