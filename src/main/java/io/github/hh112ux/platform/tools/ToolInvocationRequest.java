package io.github.hh112ux.platform.tools;

import jakarta.validation.constraints.NotNull;
import tools.jackson.databind.JsonNode;

public record ToolInvocationRequest(@NotNull JsonNode input) {
}
