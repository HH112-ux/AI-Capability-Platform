package io.github.hh112ux.platform.workflow;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import tools.jackson.databind.JsonNode;

public record WorkflowView(UUID workflowId, String workflowKey, int version, String name,
                           String description, JsonNode inputSchema, JsonNode outputSchema,
                           List<WorkflowStepView> steps, String status, String createdBy,
                           Instant createdAt, WorkflowGraph graph) {
    public WorkflowView {
        steps = List.copyOf(steps);
    }
}
