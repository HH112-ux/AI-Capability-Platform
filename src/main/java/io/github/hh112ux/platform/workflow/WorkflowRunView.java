package io.github.hh112ux.platform.workflow;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import tools.jackson.databind.JsonNode;

public record WorkflowRunView(UUID workflowRunId, String workflowKey, int workflowVersion,
                              String status, int currentStep, UUID currentRunId, UUID currentProposalId, JsonNode output,
                              Map<String, JsonNode> stepResults, long lastEventId,
                              String errorCode, String errorMessage, Instant createdAt,
                              Instant updatedAt, Instant completedAt, Map<String, WorkflowGraph.Node> nodeStates) {
}
