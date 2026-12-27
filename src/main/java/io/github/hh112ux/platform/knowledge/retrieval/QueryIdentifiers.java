package io.github.hh112ux.platform.knowledge.retrieval;

import java.util.Locale;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Mixed ASCII letter/digit tokens, including those touching Han text. */
public final class QueryIdentifiers {
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9]+");

    private QueryIdentifiers() {}

    public static Set<String> in(String text) {
        return TOKEN.matcher(text).results().map(MatchResult::group)
                .filter(t -> t.chars().anyMatch(Character::isLetter) && t.chars().anyMatch(Character::isDigit))
                .map(t -> t.toLowerCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());
    }
}
