package io.github.hh112ux.platform.tools;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.JsonNode;

public record ToolProposalRequest(@NotBlank @Size(max = 500) String target,
                                  @NotNull JsonNode input,
                                  @Min(1) @Max(86400) Integer ttlSeconds) {
    public ToolProposalRequest {
        ttlSeconds = ttlSeconds == null ? 900 : ttlSeconds;
    }
}
