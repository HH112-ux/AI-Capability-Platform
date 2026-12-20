package io.github.hh112ux.platform.workflow;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record WorkflowApproval(
        @NotBlank @Pattern(regexp = "[a-z][a-z0-9._-]{1,127}") String toolKey,
        @Min(1) int toolVersion,
        @NotBlank @Size(max = 500) String target,
        @Min(1) @Max(86400) Integer ttlSeconds) {

    public WorkflowApproval {
        ttlSeconds = ttlSeconds == null ? 900 : ttlSeconds;
    }
}
