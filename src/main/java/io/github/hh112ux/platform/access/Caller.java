package io.github.hh112ux.platform.access;

import java.time.Instant;
import java.util.Set;

public record Caller(String tenantId, String applicationId, String subject, Set<String> scopes,
                     Instant expiresAt, Instant issuedAt) {

    public Caller(String tenantId, String applicationId, String subject, Set<String> scopes) {
        this(tenantId, applicationId, subject, scopes, null, null);
    }

    public Caller(String tenantId, String applicationId, String subject, Set<String> scopes, Instant expiresAt) {
        this(tenantId, applicationId, subject, scopes, expiresAt, null);
    }

    public boolean expired() {
        return expiresAt != null && !Instant.now().isBefore(expiresAt);
    }

    public boolean can(String scope) {
        return scopes.contains(scope);
    }

    public void require(String scope) {
        if (!can(scope)) {
            throw io.github.hh112ux.platform.common.ApiException.forbidden("The caller does not hold the required scope.");
        }
    }
}
