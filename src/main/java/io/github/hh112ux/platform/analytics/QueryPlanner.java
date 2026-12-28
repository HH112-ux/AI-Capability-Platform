package io.github.hh112ux.platform.analytics;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Set;
import java.util.regex.Pattern;

import io.github.hh112ux.platform.analytics.OrderSnapshot.Metric;
import io.github.hh112ux.platform.analytics.OrderSnapshot.MetricCatalog;
import io.github.hh112ux.platform.analytics.OrderSnapshot.QueryPlan;
import io.github.hh112ux.platform.common.ApiException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.json.JsonMapper;

final class QueryPlanner {
    static final int MAX_BYTES = 2048;
    private static final String DATE = "[0-9]{4}-[0-9]{2}-[0-9]{2}";
    private static final Pattern QUESTION = Pattern.compile(
            "(?:(" + DATE + ")(?:至(" + DATE + "))?)?(?:(华东|华北)的?)?(支付订单数|实收金额)(?:是多少)?[？?]?");
    private static final String LIMIT = "maxSimulatedMicrounits";
    private static final ObjectReader JSON = JsonMapper.builder().build().reader().with(
            DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);

    record Approved(QueryPlan plan, Metric metric, int limit) {}

    static Approved parse(byte[] body, MetricCatalog catalog) {
        if (body.length > MAX_BYTES) {
            throw invalid();
        }
        try {
            JsonNode request = JSON.readTree(body);
            if (!request.isObject()) {
                throw invalid();
            }
            int limit = Integer.MAX_VALUE;
            if (request.has(LIMIT)) {
                JsonNode max = request.get(LIMIT);
                if (!max.isIntegralNumber() || !max.canConvertToInt() || max.intValue() < 1) {
                    throw invalid();
                }
                limit = max.intValue();
            }
            String metric;
            String from;
            String to;
            String region;
            if (request.has("question")) {
                only(request, Set.of("question", LIMIT));
                var match = QUESTION.matcher(string(request, "question"));
                if (!match.matches()) {
                    throw invalid();
                }
                from = match.group(1);
                to = match.group(2) == null ? from : match.group(2);
                region = match.group(3);
                metric = match.group(4).equals(OrderSnapshot.COUNT.name())
                        ? OrderSnapshot.COUNT.id() : OrderSnapshot.AMOUNT.id();
            } else {
                only(request, Set.of("metric", "from", "to", "region", LIMIT));
                metric = string(request, "metric");
                from = string(request, "from");
                to = string(request, "to");
                region = string(request, "region");
                if (metric == null || !metric.matches("[a-z_]{1,40}") || (from == null) != (to == null)
                        || (from != null && (!from.matches(DATE) || !to.matches(DATE)))) {
                    throw invalid();
                }
            }
            var source = catalog.source();
            LocalDate start = from == null ? source.firstDate() : LocalDate.parse(from);
            LocalDate end = to == null ? source.lastDate() : LocalDate.parse(to);
            if (start.isBefore(source.firstDate()) || end.isAfter(source.lastDate()) || end.isBefore(start)
                    || (region != null && !source.regions().contains(region))) {
                throw invalid();
            }
            Metric allowed = catalog.metrics().stream().filter(m -> m.id().equals(metric)).findFirst()
                    .orElseThrow(() -> ApiException.notFound("METRIC_NOT_FOUND", "No such authorized metric."));
            return new Approved(new QueryPlan(metric, start, end, region == null ? "全部" : region, "PAID"),
                    allowed, limit);
        } catch (JacksonException | DateTimeParseException ex) {
            throw invalid();
        }
    }

    private static void only(JsonNode request, Set<String> fields) {
        if (!fields.containsAll(request.propertyNames())) {
            throw invalid();
        }
    }

    private static String string(JsonNode request, String key) {
        if (!request.has(key)) {
            return null;
        }
        if (!request.get(key).isString()) {
            throw invalid();
        }
        return request.get(key).asString();
    }

    private static ApiException invalid() {
        return ApiException.badRequest("INVALID_QUERY", "Use a supported question or metric and valid filters.");
    }
}
