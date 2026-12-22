package io.github.hh112ux.platform.catalog;

import java.util.Map;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record PublishRequest(@NotNull String kind,
                             @NotBlank @Size(max = 100_000) String inputSchema,
                             @NotBlank @Size(max = 100_000) String outputSchema,
                             @NotNull Map<String, Object> executionPlan,
                             @Size(max = 2_000) String description) {
    public PublishRequest {
        executionPlan = executionPlan == null ? Map.of() : java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(executionPlan));
        description = description == null ? "" : description;
    }
}
