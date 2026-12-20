package io.github.hh112ux.platform.workflow;

import jakarta.validation.constraints.NotNull;
import tools.jackson.databind.JsonNode;

public record WorkflowRunRequest(@NotNull JsonNode input) {
}
