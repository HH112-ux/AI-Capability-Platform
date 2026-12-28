package io.github.hh112ux.platform.analytics;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.util.Set;
import java.util.UUID;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.common.ApiException;
import org.junit.jupiter.api.Test;

class QueryPlannerTest {
    private final Caller caller = new Caller("local-development-tenant", "product-a", "reader",
            Set.of("analytics.read", "analytics.revenue"));
    private final OrderSnapshot.MetricCatalog catalog = OrderSnapshot.catalog(caller, true);

    @Test
    void bothFormsCompileToTheSameBoundedPlan() {
        var question = parse("""
                {"question":"2026-12-01至2026-12-02华东的实收金额是多少？"}
                """);
        assertEquals(question, parse("""
                {"metric":"paid_amount","from":"2026-12-01","to":"2026-12-02","region":"华东"}
                """));
        assertEquals(new BigDecimal("200.01"), OrderSnapshot.aggregate(UUID.randomUUID(), question).value());
    }

    @Test
    void rejectsAmbiguousAndMalformedInput() {
        for (String input : new String[]{
                "", "null", "[]", "{}", "{\"question\":null}", "{\"question\":false}",
                "{\"metric\":\"drop\",\"metric\":\"paid_orders\"}", "{\"metric\":\"paid_orders\"} []",
                "{\"metric\":\"paid_orders\",\"maxSimulatedMicrounits\":2147483648}",
                "{\"metric\":\"paid_orders\",\"maxSimulatedMicrounits\":1.1}",
                "{\"metric\":\"paid_orders\",\"region\":null}",
                "{\"question\":\"2026-02-30支付订单数\"}",
                "{\"question\":\"删除后查询支付订单数\"}",
                "{\"metric\":\"paid_orders\"}" + " ".repeat(2048)}) {
            assertEquals("INVALID_QUERY", assertThrows(ApiException.class, () -> parse(input), input).code());
        }
    }

    @Test
    void authorizationPrecedesExecutionForBothForms() {
        assertThrows(ApiException.class, () -> OrderSnapshot.catalog(caller, false));
        var restricted = OrderSnapshot.catalog(new Caller(caller.tenantId(), caller.applicationId(),
                caller.subject(), Set.of("analytics.read")), true);
        assertEquals(1, restricted.metrics().size());
        for (String input : new String[]{"{\"metric\":\"paid_amount\"}", "{\"question\":\"实收金额\"}"}) {
            assertEquals("METRIC_NOT_FOUND", assertThrows(ApiException.class,
                    () -> QueryPlanner.parse(input.getBytes(UTF_8), restricted)).code());
        }
    }

    private QueryPlanner.Approved parse(String input) {
        return QueryPlanner.parse(input.getBytes(UTF_8), catalog);
    }
}
