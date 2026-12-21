package io.github.hh112ux.platform.tools;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record ToolRegistrationRequest(
        @NotBlank @Pattern(regexp = "[a-z][a-z0-9._-]{1,127}") String toolKey,
        @NotBlank @Size(max = 200) String name,
        @Size(max = 2000) String description,
        @NotNull ToolEffect effect,
        @NotBlank @Size(max = 4000) String endpoint,
        @NotBlank @Size(max = 100_000) String inputSchema,
        @NotBlank @Size(max = 100_000) String outputSchema,
        @Min(1) @Max(120) Integer timeoutSeconds,
        @Min(1) @Max(1_000_000) Integer maxResponseCharacters) {

    public ToolRegistrationRequest {
        description = description == null ? "" : description;
        timeoutSeconds = timeoutSeconds == null ? 30 : timeoutSeconds;
        maxResponseCharacters = maxResponseCharacters == null ? 120_000 : maxResponseCharacters;
    }
}
