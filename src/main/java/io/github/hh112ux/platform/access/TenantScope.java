package io.github.hh112ux.platform.access;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class TenantScope {

    private final JdbcTemplate jdbcTemplate;

    public TenantScope(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void activate(Caller caller) {
        activate(caller.tenantId(), caller.applicationId());
    }

    public void activate(String tenantId, String applicationId) {
        jdbcTemplate.queryForMap(
                "select set_config('app.tenant_id', ?, true), set_config('app.application_id', ?, true)",
                tenantId, applicationId);
    }

    public void activateTenantWide(String tenantId) {
        activate(tenantId, "*");
    }
}
