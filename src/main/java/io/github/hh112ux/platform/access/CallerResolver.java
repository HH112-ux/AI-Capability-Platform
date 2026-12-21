package io.github.hh112ux.platform.access;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.Collectors;

import io.github.hh112ux.platform.common.ApiException;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class CallerResolver {

    private final PlatformSecurityProperties properties;

    private final TenantScope scope;
    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;

    public CallerResolver(PlatformSecurityProperties properties, TenantScope scope, JdbcClient jdbc,
                          TransactionTemplate transactions) {
        this.properties = properties;
        this.scope = scope;
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    public Caller require(String requestedApplication, Authentication authentication) {
        if (properties.development()) {
            PlatformSecurityProperties.DevelopmentApplication application =
                    properties.developmentApplications().get(requestedApplication);
            if (application == null) {
                throw ApiException.notFound("APPLICATION_NOT_FOUND", "The application is not registered.");
            }
            Set<String> scopes = new HashSet<>(Set.of("runs.create", "runs.read", "capabilities.read",
                    "knowledge.read", "tools.read", "tools.execute", "tools.propose", "workflows.read", "workflows.run"));
            scopes.add("run_owner_only");
            scopes.addAll(application.scopes());
            if (application.admin()) {
                scopes.add("platform.catalog.manage");
                scopes.add("runs.read.all");
                scopes.add("knowledge.manage");
                scopes.add("tools.manage");
                scopes.add("tools.review");
                scopes.add("workflows.manage");
                scopes.add("workflows.read.all");
                scopes.add("workflows.cancel.all");
            }
            return new Caller(application.tenantId(), requestedApplication,
                    "local-development:" + requestedApplication, scopes);
        }

        if (!(authentication instanceof JwtAuthenticationToken jwtAuthentication)) {
            throw new ApiException(org.springframework.http.HttpStatus.UNAUTHORIZED,
                    "AUTH_INVALID", "A verified bearer token is required.");
        }
        var jwt = jwtAuthentication.getToken();
        String tenantId = jwt.getClaimAsString("tenant_id");
        String applicationId = jwt.getClaimAsString("app_id");
        if (tenantId == null || tenantId.isBlank() || applicationId == null || !applicationId.equals(requestedApplication)
                || jwt.getSubject() == null || jwt.getSubject().isBlank()) {
            throw ApiException.forbidden("The verified token is not delegated to this application.");
        }

        boolean active = transactions.execute(status -> {
            scope.activate(tenantId, applicationId);
            return jdbc.sql("""
                    select exists(select 1 from platform_applications a join platform_tenants t using (tenant_id)
                                  where a.tenant_id = :tenant and a.application_id = :app and a.active and t.active)
                    """).param("tenant", tenantId).param("app", applicationId).query(Boolean.class).single();
        });
        if (!active) {
            throw ApiException.forbidden("The verified token is not delegated to this application.");
        }
        Set<String> scopes = jwtAuthentication.getAuthorities().stream()
                .map(authority -> authority.getAuthority())
                .filter(name -> name.startsWith("SCOPE_"))
                .map(name -> name.substring("SCOPE_".length()))
                .collect(Collectors.toCollection(HashSet::new));
        Object additionalScopes = jwt.getClaim("platform_scopes");
        if (additionalScopes instanceof String value) {
            Arrays.stream(value.split("\\s+")).filter(scope -> !scope.isBlank()).forEach(scopes::add);
        } else if (additionalScopes instanceof Iterable<?> values) {
            for (Object value : values) {
                if (value instanceof String scope) {
                    scopes.add(scope);
                }
            }
        }
        if (!scopes.contains("runs.read.all")) {
            scopes.add("run_owner_only");
        }
        return new Caller(tenantId, applicationId, jwt.getSubject(), Set.copyOf(scopes));
    }
}
