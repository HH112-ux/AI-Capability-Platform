package io.github.hh112ux.platform.catalog;

import java.util.Map;

import io.github.hh112ux.platform.catalog.CapabilityKind;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record PublishRequest(@NotNull CapabilityKind kind,
                             @NotBlank @Size(max = 100_000) String inputSchema,
                             @NotBlank @Size(max = 100_000) String outputSchema,
                             @NotNull Map<String, Object> executionPlan,
                             @Size(max = 2_000) String description) {
    public PublishRequest {
        executionPlan = executionPlan == null ? Map.of() : Map.copyOf(executionPlan);
        description = description == null ? "" : description;
    }
}
