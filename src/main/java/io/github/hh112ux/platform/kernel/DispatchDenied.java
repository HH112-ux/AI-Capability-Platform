package io.github.hh112ux.platform.kernel;

import java.util.List;
import io.github.hh112ux.platform.common.ApiException;

/** A subsequent dispatch was denied after at least one external request. */
public class DispatchDenied extends ApiException {
    private final List<String> failureCodes;

    public DispatchDenied(ApiException denial, List<String> failureCodes) {
        super(denial.status(), denial.code(), denial.getMessage());
        this.failureCodes = List.copyOf(failureCodes);
    }

    public List<String> failureCodes() { return failureCodes; }
}
