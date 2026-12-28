package io.github.hh112ux.platform.analytics;

import java.util.UUID;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.access.CallerResolver;
import io.github.hh112ux.platform.access.TenantScope;
import io.github.hh112ux.platform.analytics.OrderSnapshot.MetricCatalog;
import io.github.hh112ux.platform.analytics.OrderSnapshot.QueryResult;
import io.github.hh112ux.platform.common.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

@Service
public class AnalyticsService {
    private final TenantScope scope;
    private final CallerResolver callers;
    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final boolean enabled;
    private final long dailyLimit;

    public AnalyticsService(TenantScope scope, CallerResolver callers, JdbcClient jdbc, ObjectMapper mapper,
                            @Value("${platform.analytics.enabled:false}") boolean enabled,
                            @Value("${platform.analytics.dailylimit:1200}") long dailyLimit) {
        this.scope = scope;
        this.callers = callers;
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.enabled = enabled;
        this.dailyLimit = dailyLimit;
    }

    MetricCatalog catalog(Caller caller) {
        return OrderSnapshot.catalog(caller, enabled);
    }

    @Transactional(noRollbackFor = ApiException.class)
    public QueryResult query(Caller caller, byte[] input) {
        scope.activate(caller);
        UUID id = UUID.randomUUID();
        ObjectNode detail = mapper.createObjectNode();
        try {
            var query = QueryPlanner.parse(input, catalog(caller));
            detail.put("source", OrderSnapshot.SOURCE.reference()).put("version", query.metric().version());
            detail.set("plan", mapper.valueToTree(query.plan()));
            checkBudget(caller, query.limit());
            // The caller may have expired or been revoked while waiting for the budget locks.
            callers.requireStillAllowed(caller);
            QueryResult result = OrderSnapshot.aggregate(id, query);
            detail.set("usage", mapper.valueToTree(result.usage()));
            audit(caller, id, "ANALYTICS_SUCCEEDED", detail);
            return result;
        } catch (ApiException denied) {
            audit(caller, id, "ANALYTICS_DENIED", detail.put("reason", denied.code()));
            throw denied;
        }
    }

    // Lock in the Run admission order. Read committed usage in a separate statement after acquiring both locks.
    private void checkBudget(Caller caller, int requestLimit) {
        long tenant = jdbc.sql("""
                select current_budget_limit - current_budget_spent - reserved_budget from platform_tenants
                 where tenant_id = ? and active for update
                """).param(caller.tenantId()).query(Long.class).optional().orElseThrow(AnalyticsService::inactive);
        long application = jdbc.sql("""
                select daily_budget_limit - case when daily_budget_date < current_date then 0 else daily_budget_spent end
                       - reserved_budget from platform_applications
                 where tenant_id = ? and application_id = ? and active for update
                """).params(caller.tenantId(), caller.applicationId()).query(Long.class).optional()
                .orElseThrow(AnalyticsService::inactive);
        long spent = jdbc.sql("""
                select coalesce(sum((detail #>> '{usage,simulatedMicrounits}')::integer), 0)
                  from platform_audit_events
                 where tenant_id = ? and application_id = ? and action = 'ANALYTICS_SUCCEEDED'
                   and resource_type = 'ANALYTICS_QUERY' and created_at >= current_date
                """).params(caller.tenantId(), caller.applicationId()).query(Long.class).single();
        long remaining = Math.min(dailyLimit, Math.min(tenant, application));
        if (requestLimit < OrderSnapshot.COST || remaining < OrderSnapshot.COST || spent > remaining - OrderSnapshot.COST) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "QUERY_BUDGET_EXCEEDED",
                    "The query exceeds its simulated budget.");
        }
    }

    private static ApiException inactive() {
        return ApiException.forbidden("The tenant or application is inactive.");
    }

    private void audit(Caller caller, UUID id, String action, ObjectNode detail) {
        jdbc.sql("""
                insert into platform_audit_events(tenant_id, application_id, actor, action, resource_type, resource_id, detail)
                values (?, ?, ?, ?, 'ANALYTICS_QUERY', ?, ?::jsonb)
                """).params(caller.tenantId(), caller.applicationId(), caller.subject(), action,
                id.toString(), detail.toString()).update();
    }
}
