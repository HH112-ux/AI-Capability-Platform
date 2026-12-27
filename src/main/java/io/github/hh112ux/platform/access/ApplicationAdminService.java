package io.github.hh112ux.platform.access;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;

import io.github.hh112ux.platform.access.ApplicationAdminController.ApplicationAuditEvent;
import io.github.hh112ux.platform.access.ApplicationAdminController.ApplicationDirectory;
import io.github.hh112ux.platform.access.ApplicationAdminController.ApplicationSummary;
import io.github.hh112ux.platform.common.ApiException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ApplicationAdminService {
    private static final String MANAGE = "platform.applications.manage";
    private static final String READ = "platform.applications.read";

    private final TenantScope scope;
    private final JdbcClient jdbc;

    public ApplicationAdminService(TenantScope scope, JdbcClient jdbc) {
        this.scope = scope;
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public ApplicationDirectory list(Caller caller) {
        requireRead(caller);
        scope.activateTenantWide(caller.tenantId());
        var applications = jdbc.sql("""
                select application_id, display_name, active, created_at
                from platform_applications where tenant_id = :tenant order by application_id
                """).param("tenant", caller.tenantId()).query(ApplicationAdminService::summary).list();
        return new ApplicationDirectory(caller.can(MANAGE), applications);
    }

    @Transactional
    public ApplicationSummary register(Caller caller, String target, String displayName) {
        caller.require(MANAGE);
        scope.activate(caller.tenantId(), target);
        var inserted = jdbc.sql("""
                insert into platform_applications(tenant_id, application_id, display_name, active)
                values (:tenant, :target, :name, false)
                on conflict (tenant_id, application_id) do nothing
                returning application_id, display_name, active, created_at
                """).param("tenant", caller.tenantId()).param("target", target).param("name", displayName)
                .query(ApplicationAdminService::summary).optional();
        if (inserted.isPresent()) {
            writeAudit(caller, target, "APPLICATION_REGISTERED");
            return inserted.get();
        }
        ApplicationSummary existing = find(caller, target, false);
        if (!existing.displayName().equals(displayName)) {
            throw ApiException.conflict("APPLICATION_ALREADY_REGISTERED",
                    "The application ID is registered with a different display name.");
        }
        return existing;
    }

    @Transactional
    public ApplicationSummary setStatus(Caller caller, String target, boolean active) {
        caller.require(MANAGE);
        scope.activate(caller.tenantId(), target);
        ApplicationSummary existing = find(caller, target, true);
        if (!active && caller.applicationId().equals(target)) {
            throw ApiException.conflict("APPLICATION_IS_MANAGEMENT_CONTEXT",
                    "Use a separate active management application to disable this application.");
        }
        if (existing.active() == active) {
            return existing;
        }
        var changed = jdbc.sql("""
                update platform_applications set active = :active
                where tenant_id = :tenant and application_id = :target
                returning application_id, display_name, active, created_at
                """).param("tenant", caller.tenantId()).param("target", target).param("active", active)
                .query(ApplicationAdminService::summary).single();
        writeAudit(caller, target, active ? "APPLICATION_ENABLED" : "APPLICATION_DISABLED");
        return changed;
    }

    @Transactional(readOnly = true)
    public List<ApplicationAuditEvent> audit(Caller caller, String target, int limit, Long beforeAuditId) {
        requireRead(caller);
        scope.activate(caller.tenantId(), target);
        find(caller, target, false);
        return jdbc.sql("""
                select audit_id, action, created_at from platform_audit_events
                where tenant_id = :tenant and application_id = :target and resource_type = 'APPLICATION'
                  and resource_id = :target
                  and action in ('APPLICATION_REGISTERED', 'APPLICATION_ENABLED', 'APPLICATION_DISABLED')
                  and audit_id < coalesce(cast(:before as bigint), 9223372036854775807)
                order by audit_id desc limit :limit
                """).param("tenant", caller.tenantId()).param("target", target)
                .param("before", beforeAuditId).param("limit", limit)
                .query((rs, row) -> new ApplicationAuditEvent(rs.getString("audit_id"),
                        rs.getString("action"), rs.getObject("created_at", OffsetDateTime.class).toInstant()))
                .list();
    }

    private ApplicationSummary find(Caller caller, String target, boolean lock) {
        String query = """
                select application_id, display_name, active, created_at
                from platform_applications where tenant_id = :tenant and application_id = :target
                """;
        return jdbc.sql(lock ? query + "for update" : query)
                .param("tenant", caller.tenantId()).param("target", target)
                .query(ApplicationAdminService::summary).optional()
                .orElseThrow(() -> ApiException.notFound("APPLICATION_NOT_FOUND", "The application is not registered."));
    }

    private void writeAudit(Caller caller, String target, String action) {
        jdbc.sql("""
                insert into platform_audit_events (tenant_id, application_id, actor, action, resource_type, resource_id)
                values (:tenant, :target, :actor, :action, 'APPLICATION', :target)
                """).param("tenant", caller.tenantId()).param("target", target)
                .param("actor", caller.subject()).param("action", action).update();
    }

    private static void requireRead(Caller caller) {
        if (!caller.can(MANAGE)) {
            caller.require(READ);
        }
    }

    private static ApplicationSummary summary(ResultSet rs, int row) throws SQLException {
        return new ApplicationSummary(rs.getString("application_id"), rs.getString("display_name"),
                rs.getBoolean("active"), rs.getObject("created_at", OffsetDateTime.class).toInstant());
    }
}
