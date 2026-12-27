package io.github.hh112ux.platform.access;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Set;

import io.github.hh112ux.platform.common.ApiException;
import jakarta.servlet.http.HttpServletRequest;

record UsageWindow(LocalDate from, LocalDate to) {
    static UsageWindow parse(HttpServletRequest request, String start, String end, Set<String> filters) {
        request.getParameterMap().forEach((name, values) -> {
            if (!filters.contains(name) || values.length != 1 || values[0].isBlank()) throw invalid();
        });
        var from = date(start);
        var to = date(end);
        if (to.isBefore(from) || to.isAfter(from.plusDays(92))) throw invalid();
        return new UsageWindow(from, to);
    }

    Map<String, Object> bounds() {
        return Map.of("start", from.atStartOfDay().atOffset(ZoneOffset.UTC),
                "end", to.plusDays(1).atStartOfDay().atOffset(ZoneOffset.UTC));
    }

    private static LocalDate date(String value) {
        if (value == null || !value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}") || value.startsWith("0000")) {
            throw invalid();
        }
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException e) {
            throw invalid();
        }
    }

    private static ApiException invalid() {
        return ApiException.badRequest("INVALID_USAGE_FILTER", "Supply a UTC date range of 1 to 93 days and valid filters.");
    }
}
