package io.github.hh112ux.platform.tools;

import java.time.Instant;
import java.util.UUID;

import tools.jackson.databind.JsonNode;

public record ToolProposalView(UUID proposalId, String toolKey, int toolVersion, String requestedBy,
                               String target, JsonNode input, String requestHash, String status,
                               Instant createdAt, Instant expiresAt, String decidedBy, Instant decidedAt,
                               UUID workflowRunId, String workflowStepKey, UUID agentRunId) {
}
