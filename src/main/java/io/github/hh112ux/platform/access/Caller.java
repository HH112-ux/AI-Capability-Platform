package io.github.hh112ux.platform.access;

import java.util.Set;

public record Caller(String tenantId, String applicationId, String subject, Set<String> scopes) {

    public boolean can(String scope) {
        return scopes.contains(scope);
    }

    public void require(String scope) {
        if (!can(scope)) {
            throw io.github.hh112ux.platform.common.ApiException.forbidden("The caller does not hold the required scope.");
        }
    }
}
