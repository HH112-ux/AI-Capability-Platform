package io.github.hh112ux.platform.analytics;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.common.ApiException;

final class OrderSnapshot {
    private static final LocalDate FIRST = LocalDate.of(2026, 12, 1);
    private static final List<String> REGIONS = List.of("华东", "华北");
    static final Source SOURCE = new Source("synthetic://orders/v1", Instant.parse("2026-12-04T00:00:00Z"),
            FIRST, FIRST.plusDays(2), "UTC", REGIONS);
    static final Metric COUNT = new Metric("paid_orders", "支付订单数", 1, "单",
            "按 UTC 支付日（含首尾）和地区统计 PAID 订单，每单一行，排除取消及全额退款。");
    static final Metric AMOUNT = new Metric("paid_amount", "实收金额", 1, "CNY",
            "按 UTC 支付日（含首尾）和地区汇总 PAID 订单实收分并换算为元，排除取消及全额退款。");

    private enum Status { PAID, CANCELLED, REFUNDED }
    private record Order(LocalDate day, String region, Status status, long cents) {}
    private static final List<Order> ORDERS = List.of(
            new Order(FIRST, "华东", Status.PAID, 12050),
            new Order(FIRST, "华北", Status.PAID, 2999),
            new Order(FIRST.plusDays(1), "华东", Status.PAID, 7951),
            new Order(FIRST.plusDays(1), "华北", Status.CANCELLED, 10000),
            new Order(FIRST.plusDays(2), "华东", Status.REFUNDED, 5000),
            new Order(FIRST.plusDays(2), "华北", Status.PAID, 500));
    static final int COST = 2 * ORDERS.size();

    record Source(String reference, Instant asOf, LocalDate firstDate, LocalDate lastDate,
                  String timeZone, List<String> regions) {}
    record Metric(String id, String name, int version, String unit, String definition) {}
    record MetricCatalog(Source source, List<Metric> metrics) {}
    record QueryPlan(String metric, LocalDate from, LocalDate to, String region, String status) {}
    record QueryUsage(int rowsScanned, int rowsMatched, int tokens, int simulatedMicrounits, String costStatus) {}
    record QueryResult(UUID queryId, QueryPlan plan, Metric metric, BigDecimal value, Source source, QueryUsage usage) {}

    static MetricCatalog catalog(Caller caller, boolean enabled) {
        caller.require("analytics.read");
        if (!enabled || !"local-development-tenant".equals(caller.tenantId())
                || !"product-a".equals(caller.applicationId())) {
            throw ApiException.notFound("DATASET_NOT_FOUND", "No dataset is available.");
        }
        return new MetricCatalog(SOURCE, caller.can("analytics.revenue") ? List.of(COUNT, AMOUNT) : List.of(COUNT));
    }

    static QueryResult aggregate(UUID id, QueryPlanner.Approved query) {
        QueryPlan plan = query.plan();
        Metric metric = query.metric();
        int matches = 0;
        long cents = 0;
        for (Order order : ORDERS) {
            if (order.status() == Status.PAID && !order.day().isBefore(plan.from()) && !order.day().isAfter(plan.to())
                    && (plan.region().equals("全部") || plan.region().equals(order.region()))) {
                matches++;
                cents += order.cents();
            }
        }
        BigDecimal value = metric.equals(COUNT) ? BigDecimal.valueOf(matches) : BigDecimal.valueOf(cents, 2);
        return new QueryResult(id, plan, metric, value, SOURCE, new QueryUsage(ORDERS.size(), matches, 0, COST, "UNKNOWN"));
    }
}
