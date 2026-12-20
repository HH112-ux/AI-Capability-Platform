package io.github.hh112ux.platform.runtime;

import io.github.hh112ux.platform.common.ApiException;

public final class IdempotencyConflictException extends ApiException {

    public IdempotencyConflictException() {
        super(org.springframework.http.HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT",
                "This idempotency key already exists for a different request.");
    }
}
