package io.github.hh112ux.platform.access;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.Collectors;

import io.github.hh112ux.platform.common.ApiException;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

@Component
public class CallerResolver {

    private final PlatformSecurityProperties properties;

    private final ApplicationAccess access;
    private final SubjectAccessService subjectAccess;

    public CallerResolver(PlatformSecurityProperties properties, ApplicationAccess access,
                          SubjectAccessService subjectAccess) {
        this.properties = properties;
        this.access = access;
        this.subjectAccess = subjectAccess;
    }

    public boolean stillAllowed(Caller caller) {
        try {
            requireStillAllowed(caller);
            return true;
        } catch (ApiException exception) {
            return false;
        }
    }

    public void requireStillAllowed(Caller caller) {
        if ((!properties.development() && (caller.expiresAt() == null || caller.issuedAt() == null))
                || caller.expired()) {
            throw new ApiException(org.springframework.http.HttpStatus.UNAUTHORIZED,
                    "AUTH_INVALID", "A current bearer token is required.");
        }
        access.requireActive(caller.tenantId(), caller.applicationId());
        subjectAccess.requireAvailable(caller.tenantId(), caller.applicationId(),
                caller.subject(), caller.issuedAt());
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
                scopes.add("platform.access.manage");
            }
            Caller caller = new Caller(application.tenantId(), requestedApplication,
                    "local-development:" + requestedApplication, scopes);
            subjectAccess.requireAvailable(caller.tenantId(), caller.applicationId(), caller.subject(), null);
            return caller;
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

        if (!access.active(tenantId, applicationId)) {
            throw ApiException.forbidden("The verified token is not delegated to this application.");
        }
        subjectAccess.requireAvailable(tenantId, applicationId, jwt.getSubject(), jwt.getIssuedAt());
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
        return new Caller(tenantId, applicationId, jwt.getSubject(), Set.copyOf(scopes),
                jwt.getExpiresAt(), jwt.getIssuedAt());
    }
}
