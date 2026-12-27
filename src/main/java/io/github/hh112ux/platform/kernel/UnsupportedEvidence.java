package io.github.hh112ux.platform.kernel;

import io.github.hh112ux.platform.common.ApiException;
import org.springframework.http.HttpStatus;

/** Preserve the public output error while distinguishing unsupported content from invalid structure. */
public final class UnsupportedEvidence extends ApiException {
    public UnsupportedEvidence(String message) {
        super(HttpStatus.UNPROCESSABLE_ENTITY, "OUTPUT_INVALID", message);
    }
}
