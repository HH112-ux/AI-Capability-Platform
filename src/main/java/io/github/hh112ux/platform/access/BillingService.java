package io.github.hh112ux.platform.access;

import java.math.BigInteger;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.runtime.BillingProperties;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import static com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS;

@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class BillingService {
    private final JdbcClient jdbc;
    private final TenantScope scope;
    private final BillingProperties billing;

    public BillingService(JdbcClient jdbc, TenantScope scope, BillingProperties billing) {
        this.jdbc = jdbc;
        this.scope = scope;
        this.billing = billing;
    }

    public record BillingReport(String targetApplicationId, LocalDate from, LocalDate to,
                                List<LedgerSummary> currencies, BudgetSnapshot budgets) {}

    @JsonInclude(ALWAYS)
    public record LedgerSummary(String currency, long runs, long reservedRuns, long releasedRuns,
                                long pendingRuns, long settledRuns, long lateRuns, long inconsistentRuns,
                                long unknownCostRuns,
                                @Schema(types = {"string","null"}) String reservedMicrounits,
                                @Schema(types = {"string","null"}) String releasedMicrounits,
                                @Schema(types = {"string","null"}) String outstandingMicrounits,
                                @Schema(types = {"string","null"}) String estimatedMicrounits,
                                @Schema(types = {"string","null"}) String settledMicrounits) {}

    @JsonInclude(ALWAYS)
    public record RunLedger(UUID runId, String capabilityId, int version, long bindingRevision, String status,
                            String currency, String state, String costStatus,
                            @Schema(types = {"string","null"}) String estimatedMicrounits,
                            List<LedgerEntry> entries) {}

    @JsonInclude(ALWAYS)
    public record LedgerEntry(String type, Instant recordedAt,
                              @Schema(types = {"string","null"}) String amountMicrounits) {}

    public record BudgetSnapshot(LocalDate asOf, String timeZone, String currency, boolean currencyConsistent, boolean active,
                                 BudgetBalance tenant, BudgetBalance application, List<BindingBudget> bindings) {}
    public record BindingBudget(String capabilityId, int version, long bindingRevision, String perRunLimitMicrounits,
                                BudgetBalance daily) {}
    @JsonInclude(ALWAYS)
    public record BudgetBalance(String limitMicrounits,
                                @Schema(types = {"string","null"}) String spentMicrounits,
                                @Schema(types = {"string","null"}) String reservedMicrounits,
                                @Schema(types = {"string","null"}) String remainingMicrounits) {}

    // V2 permits one row of each type per Run. A reconciliation does not consume a second reservation.
    private static final String RECEIPTS = """
            with receipts as (
                select r.run_id, r.capability_id, r.capability_version, r.binding_revision, r.status,
                       r.budget_currency as currency, r.usage_json as u, r.budget_reserved,
                       hold.amount as reserved, refund.amount as released, pending.amount as pending,
                       paid.amount as settled
                from ai_runs r
                left join platform_budget_ledger hold on hold.run_id=r.run_id and hold.entry_type='RESERVATION'
                    and hold.tenant_id=r.tenant_id and hold.application_id=r.application_id
                left join platform_budget_ledger refund on refund.run_id=r.run_id and refund.entry_type='RELEASE'
                    and refund.tenant_id=r.tenant_id and refund.application_id=r.application_id
                left join platform_budget_ledger pending on pending.run_id=r.run_id and pending.entry_type='RECONCILIATION'
                    and pending.tenant_id=r.tenant_id and pending.application_id=r.application_id
                left join platform_budget_ledger paid on paid.run_id=r.run_id and paid.entry_type='SETTLEMENT'
                    and paid.tenant_id=r.tenant_id and paid.application_id=r.application_id
                where r.tenant_id=:tenant and r.application_id=:app
            """;

    private static final String CLASSIFY = UsageSql.CLASSIFY_RECEIPTS + """
            , ledger as (
                select *,
                    case
                      when reserved is distinct from budget_reserved
                        or (released is not null and (released <> reserved or pending is not null or price is not null))
                        or (pending is not null and pending <> reserved)
                        or (pending is not null and settled is null and price is not null)
                        or (u->>'currency' is not null and u->>'currency' <> currency)
                        or (settled is not null and price is not null and price <> settled)
                        or (status in ('RUNNING','QUEUED') and coalesce(pending,released,settled) is not null)
                        then 'INCONSISTENT'
                      when released is not null then 'RELEASED'
                      when settled is not null and pending is not null then 'LATE_SETTLED'
                      when settled is not null then 'SETTLED'
                      when pending is not null then 'RECONCILING'
                      when status in ('RUNNING','QUEUED') then 'RESERVED'
                      else 'INCONSISTENT'
                    end as state
                from priced
            )
            """;

    private static final String SUMMARY = RECEIPTS +
            " and r.created_at >= :start and r.created_at < :end " + CLASSIFY + """
            select currency, count(*) as runs,
                count(*) filter (where state='RESERVED') as reserved_runs,
                count(*) filter (where state='RELEASED') as released_runs,
                count(*) filter (where state='RECONCILING') as pending_runs,
                count(*) filter (where state in ('SETTLED','LATE_SETTLED')) as settled_runs,
                count(*) filter (where state='LATE_SETTLED') as late_runs,
                count(*) filter (where state='INCONSISTENT') as inconsistent_runs,
                count(*) filter (where price is null) as unknown_runs,
                sum(reserved) as reserved, sum(released) as released,
                case when count(*) filter (where state='INCONSISTENT') = 0
                    then sum(case when state in ('RESERVED','RECONCILING') then reserved else 0 end) end as outstanding,
                sum(price) as price, sum(settled) filter (where price is not null) as settled
            from ledger group by currency order by currency
            """;

    public BillingReport report(Caller caller, String target, UsageWindow window) {
        authorize(caller);
        // Budget counters are not partitioned by currency. Never present mixed counters as one amount.
        scope.activateTenantWide(caller.tenantId());
        boolean consistent = jdbc.sql("""
                select not exists(select 1 from ai_runs where tenant_id=:tenant and budget_currency <> :currency)
                """).param("tenant", caller.tenantId()).param("currency", billing.currency()).query(Boolean.class).single();
        activateTarget(caller, target);
        var summaries = jdbc.sql(SUMMARY).params(window.bounds()).param("tenant", caller.tenantId()).param("app", target)
                .query((r, i) -> new LedgerSummary(r.getString("currency"), r.getLong("runs"),
                        r.getLong("reserved_runs"), r.getLong("released_runs"), r.getLong("pending_runs"),
                        r.getLong("settled_runs"), r.getLong("late_runs"), r.getLong("inconsistent_runs"),
                        r.getLong("unknown_runs"), r.getString("reserved"), r.getString("released"),
                        r.getString("outstanding"), r.getString("price"), r.getString("settled"))).list();
        return new BillingReport(target, window.from(), window.to(), summaries, budgets(caller, target, consistent));
    }

    public RunLedger run(Caller caller, String target, UUID runId) {
        authorize(caller);
        activateTarget(caller, target);
        var query = RECEIPTS + " and r.run_id=:id " + CLASSIFY + """
                select capability_id, capability_version, binding_revision, status, currency, state, price from ledger
                """;
        record Header(String capability, int version, long revision, String status, String currency, String state,
                      String price) {}
        var header = jdbc.sql(query).param("tenant", caller.tenantId()).param("app", target).param("id", runId)
                .query((r, i) -> new Header(r.getString("capability_id"), r.getInt("capability_version"),
                        r.getLong("binding_revision"), r.getString("status"), r.getString("currency"),
                        r.getString("state"), r.getString("price"))).optional()
                .orElseThrow(() -> ApiException.notFound("RUN_NOT_FOUND", "The Run is not available."));
        var entries = jdbc.sql("""
                select entry_type, created_at, amount from platform_budget_ledger
                where tenant_id=:tenant and application_id=:app and run_id=:id
                order by created_at, ledger_id
                """).param("tenant", caller.tenantId()).param("app", target).param("id", runId)
                .query((r, i) -> {
                    String type = r.getString("entry_type");
                    boolean unknown = type.equals("SETTLEMENT") && header.price() == null;
                    return new LedgerEntry(type, r.getObject("created_at", OffsetDateTime.class).toInstant(),
                            unknown ? null : r.getString("amount"));
                }).list();
        return new RunLedger(runId, header.capability(), header.version(), header.revision(), header.status(),
                header.currency(), header.state(), header.price() == null ? "UNKNOWN" : "ESTIMATED",
                header.price(), entries);
    }

    private void authorize(Caller caller) {
        caller.require("platform.billing.read");
        if (!caller.can("platform.applications.manage")) caller.require("platform.applications.read");
    }

    private void activateTarget(Caller caller, String target) {
        scope.activate(caller.tenantId(), target);
        if (!jdbc.sql("""
                select exists(select 1 from platform_applications where tenant_id=:tenant and application_id=:app)
                """).param("tenant", caller.tenantId()).param("app", target).query(Boolean.class).single()) {
            throw ApiException.notFound("APPLICATION_NOT_FOUND", "The application is not registered.");
        }
    }

    private BudgetSnapshot budgets(Caller caller, String app, boolean consistent) {
        var bindings = jdbc.sql("""
                select capability_id, version, binding_revision, budget_limit, daily_budget_limit,
                       case when daily_budget_date < current_date then 0 else daily_budget_spent end as spent,
                       reserved_budget
                from application_capability_bindings
                where tenant_id=:tenant and application_id=:app and status='ACTIVE'
                order by capability_id, version
                """).param("tenant", caller.tenantId()).param("app", app)
                .query((r, i) -> new BindingBudget(r.getString("capability_id"), r.getInt("version"),
                        r.getLong("binding_revision"), r.getString("budget_limit"),
                        balance(r, "daily_budget_limit", "spent", "reserved_budget", consistent))).list();
        return jdbc.sql("""
                select current_date as today, current_setting('TimeZone') as zone, t.current_budget_limit, t.current_budget_spent,
                       t.reserved_budget as tenant_reserved, a.active, a.daily_budget_limit,
                       case when a.daily_budget_date < current_date then 0 else a.daily_budget_spent end as spent,
                       a.reserved_budget
                from platform_tenants t join platform_applications a using (tenant_id)
                where t.tenant_id=:tenant and a.application_id=:app
                """).param("tenant", caller.tenantId()).param("app", app)
                .query((r, i) -> new BudgetSnapshot(r.getObject("today", LocalDate.class), r.getString("zone"), billing.currency(),
                        consistent, r.getBoolean("active"),
                        balance(r, "current_budget_limit", "current_budget_spent", "tenant_reserved", consistent),
                        balance(r, "daily_budget_limit", "spent", "reserved_budget", consistent), bindings)).single();
    }

    private static BudgetBalance balance(ResultSet row, String limit, String spent, String reserved,
                                         boolean consistent) throws SQLException {
        String cap = row.getString(limit);
        if (!consistent) return new BudgetBalance(cap, null, null, null);
        String used = row.getString(spent), held = row.getString(reserved);
        var remaining = new BigInteger(cap).subtract(new BigInteger(used)).subtract(new BigInteger(held));
        return new BudgetBalance(cap, used, held, remaining.toString());
    }
}
