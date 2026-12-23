package io.github.hh112ux.platform.common;

import java.math.BigDecimal;
import java.util.regex.Pattern;

public final class SourceNumbers {

    public static final Pattern TOKEN = Pattern.compile(
            "(?<![\\p{L}\\d.,+-])[+-]?(?:(?:\\d{1,3}(?:,\\d{3})+)|\\d+)(?:\\.\\d+)?(?![\\p{L}\\d]|[.,](?=\\S))");

    private SourceNumbers() {
    }

    public static BigDecimal parse(String token) {
        return new BigDecimal(token.replace(",", ""));
    }
}
