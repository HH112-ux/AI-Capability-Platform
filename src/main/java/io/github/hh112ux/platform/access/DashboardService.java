package io.github.hh112ux.platform.access;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import io.github.hh112ux.platform.common.ApiException;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import static com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS;

@Service
public class DashboardService {
    private final JdbcClient jdbc;
    private final TenantScope scope;
    private final ApplicationAccess access;

    public DashboardService(JdbcClient jdbc, TenantScope scope, ApplicationAccess access) {
        this.jdbc = jdbc;
        this.scope = scope;
        this.access = access;
    }

    @JsonInclude(ALWAYS)
    public record Dashboard(LocalDate from, LocalDate to,
                            @Schema(types = {"string", "null"}) String targetApplicationId, List<String> applicationIds,
                            DashboardMetrics totals, List<DashboardDay> daily, long dispatches,
                            long retryAttempts, long attributedCalls, long runsWithoutSnapshot,
                            List<DashboardModel> models) {}
    public record DashboardDay(LocalDate date, @JsonUnwrapped DashboardMetrics metrics) {}
    @JsonInclude(ALWAYS)
    public record DashboardMetrics(long calls, long terminal, long succeeded,
                                   @Schema(types = {"number", "null"}) BigDecimal successRate,
                                   DashboardTokens confirmed, DashboardTokens estimated, long unknownTokenRuns,
                                   List<DashboardCost> costs) {}
    @JsonInclude(ALWAYS)
    public record DashboardTokens(long runs, @Schema(types = {"integer", "null"}) BigInteger inputTokens,
                                  @Schema(types = {"integer", "null"}) BigInteger outputTokens) {}
    @JsonInclude(ALWAYS)
    public record DashboardCost(String currency, @Schema(types = {"string", "null"}) String estimatedMicrounits,
                                @Schema(types = {"string", "null"}) String settledMicrounits,
                                long unknownRuns) {}
    public record DashboardModel(String model, long calls, long dispatches, BigDecimal share) {}

    private static final String FILTER = """
            where r.tenant_id = :tenant and (:allApps or r.application_id = :target)
              and r.created_at >= :start and r.created_at < :end
            """;

    // SETTLEMENT is unique per Run. Never fan out amounts or tokens across dispatch snapshots.
    private static final String METRICS = """
            with receipts as (
                select (r.created_at at time zone 'UTC')::date as day, r.status,
                       r.budget_currency as currency, r.usage_json as u, l.amount,
                       coalesce(jsonb_array_length(r.model_calls), 0) = 0 as missing_snapshot
                from ai_runs r
                left join platform_budget_ledger l on l.tenant_id = r.tenant_id
                    and l.application_id = r.application_id and l.run_id = r.run_id
                    and l.entry_type = 'SETTLEMENT'
            """ + FILTER + UsageSql.CLASSIFY_RECEIPTS + """
            select day, currency, count(*) as calls,
                   count(*) filter (where status in ('SUCCEEDED','FAILED','TIMED_OUT','CANCELLED')) as terminal,
                   count(*) filter (where status = 'SUCCEEDED') as succeeded,
                   count(*) filter (where missing_snapshot) as missing,
                   count(*) filter (where estimated = 'false') as confirmed,
                   sum((u->>'inputTokens')::numeric) filter (where estimated = 'false') as confirmed_input,
                   sum((u->>'outputTokens')::numeric) filter (where estimated = 'false') as confirmed_output,
                   count(*) filter (where estimated = 'true') as estimates,
                   sum((u->>'inputTokens')::numeric) filter (where estimated = 'true') as estimated_input,
                   sum((u->>'outputTokens')::numeric) filter (where estimated = 'true') as estimated_output,
                   sum(price) as price, sum(amount) filter (where price is not null) as settled,
                   count(*) - count(price) as unknown_cost
            from priced
            group by grouping sets ((day, currency), (currency))
            order by day, currency
            """;

    // Each Run contributes at most one model attribution. Previous attempts still count as dispatches.
    private static final String MODELS = """
            select case when jsonb_typeof(snapshot->'modelVersion') = 'string'
                        then nullif(trim(snapshot->>'modelVersion'), '') end as model,
                   count(*) as dispatches, count(*) filter (where position = jsonb_array_length(r.model_calls)) as calls
            from ai_runs r cross join lateral jsonb_array_elements(r.model_calls) with ordinality as d(snapshot, position)
            """ + FILTER + """
            group by 1 order by calls desc, model
            """;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Dashboard read(Caller caller, UsageWindow window, String target) {
        LocalDate from = window.from(), to = window.to();
        caller.require("platform.dashboard.read");
        if (!caller.can("platform.applications.manage")) caller.require("platform.applications.read");
        access.requireActive(caller.tenantId(), caller.applicationId());
        scope.activateTenantWide(caller.tenantId());
        var apps = jdbc.sql("""
                select application_id from platform_applications
                where tenant_id = :tenant order by application_id
                """).param("tenant", caller.tenantId()).query(String.class).list();
        if (target != null) {
            if (!apps.contains(target)) {
                throw ApiException.notFound("APPLICATION_NOT_FOUND", "The application is not registered.");
            }
            scope.activate(caller.tenantId(), target);
        }
        var filters = new HashMap<>(window.bounds());
        filters.put("tenant", caller.tenantId());
        filters.put("target", target == null ? "" : target);
        filters.put("allApps", target == null);
        var totals = new Bucket();
        Map<LocalDate, Bucket> days = new HashMap<>();
        jdbc.sql(METRICS).params(filters).query(row -> {
            LocalDate date = row.getObject("day", LocalDate.class);
            Bucket bucket = date == null ? totals : days.computeIfAbsent(date, key -> new Bucket());
            bucket.calls += row.getLong("calls");
            bucket.terminal += row.getLong("terminal");
            bucket.succeeded += row.getLong("succeeded");
            bucket.missing += row.getLong("missing");
            bucket.confirmed.add(row.getLong("confirmed"), row.getBigDecimal("confirmed_input"),
                    row.getBigDecimal("confirmed_output"));
            bucket.estimated.add(row.getLong("estimates"), row.getBigDecimal("estimated_input"),
                    row.getBigDecimal("estimated_output"));
            bucket.costs.add(new DashboardCost(row.getString("currency"), row.getString("price"),
                    row.getString("settled"), row.getLong("unknown_cost")));
        });
        var daily = from.datesUntil(to.plusDays(1))
                .map(day -> new DashboardDay(day, days.computeIfAbsent(day, key -> new Bucket()).metrics())).toList();

        record Count(String model, long calls, long dispatches) {}
        var counts = jdbc.sql(MODELS).params(filters)
                .query((row, i) -> new Count(row.getString("model"), row.getLong("calls"),
                        row.getLong("dispatches"))).list();
        long dispatches = counts.stream().mapToLong(Count::dispatches).sum();
        long retries = dispatches - (totals.calls - totals.missing);
        var attributed = counts.stream().filter(c -> c.model() != null && c.calls() > 0).toList();
        long calls = attributed.stream().mapToLong(Count::calls).sum();
        var models = attributed.stream().map(c -> new DashboardModel(c.model(), c.calls(), c.dispatches(),
                ratio(c.calls(), calls))).toList();
        return new Dashboard(from, to, target, apps, totals.metrics(), daily, dispatches, retries, calls,
                totals.missing, models);
    }

    private static BigDecimal ratio(long count, long total) {
        return total == 0 ? null : BigDecimal.valueOf(count).divide(BigDecimal.valueOf(total), 6, RoundingMode.HALF_UP);
    }

    private static final class Bucket {
        long calls, terminal, succeeded, missing;
        final TokenSum confirmed = new TokenSum();
        final TokenSum estimated = new TokenSum();
        final List<DashboardCost> costs = new ArrayList<>();

        DashboardMetrics metrics() {
            return new DashboardMetrics(calls, terminal, succeeded, ratio(succeeded, terminal),
                    confirmed.tokens(), estimated.tokens(), calls - confirmed.runs - estimated.runs, costs);
        }
    }

    private static final class TokenSum {
        long runs;
        BigInteger input = BigInteger.ZERO;
        BigInteger output = BigInteger.ZERO;

        void add(long count, BigDecimal in, BigDecimal out) {
            if (count == 0) return;
            runs += count;
            input = input.add(in.toBigIntegerExact());
            output = output.add(out.toBigIntegerExact());
        }

        DashboardTokens tokens() {
            return new DashboardTokens(runs, runs == 0 ? null : input, runs == 0 ? null : output);
        }
    }
}
