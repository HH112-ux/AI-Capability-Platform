package io.github.hh112ux.platform.workflow;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record WorkflowReadTool(
        @NotBlank @Pattern(regexp = "[a-z][a-z0-9._-]{1,127}") String toolKey,
        @Min(1) int toolVersion) {}
