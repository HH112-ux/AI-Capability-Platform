package io.github.hh112ux.platform.runtime;

import java.util.Map;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.JsonNode;

public record RunRequest(@NotNull JsonNode input, @Size(max = 24) Map<String, String> options, RunMode mode) {
    public RunRequest {
        options = options == null ? Map.of() : Map.copyOf(options);
        mode = mode == null ? RunMode.SYNC : mode;
    }
}
