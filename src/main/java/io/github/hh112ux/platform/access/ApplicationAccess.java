package io.github.hh112ux.platform.access;

import io.github.hh112ux.platform.common.ApiException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class ApplicationAccess {
    private final TenantScope scope;
    private final JdbcClient jdbc;

    public ApplicationAccess(TenantScope scope, JdbcClient jdbc) {
        this.scope = scope;
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public boolean active(String tenantId, String applicationId) {
        scope.activate(tenantId, applicationId);
        return jdbc.sql("""
                select exists(select 1 from platform_applications a join platform_tenants t using (tenant_id)
                              where a.tenant_id = :tenant and a.application_id = :app and a.active and t.active)
                """).param("tenant", tenantId).param("app", applicationId).query(Boolean.class).single();
    }

    @Transactional(readOnly = true)
    public void requireActive(String tenantId, String applicationId) {
        if (!active(tenantId, applicationId)) {
            throw new ApiException(org.springframework.http.HttpStatus.FORBIDDEN,
                    "APPLICATION_INACTIVE", "The tenant or application is no longer active.");
        }
    }
}
