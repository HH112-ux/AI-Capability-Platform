package io.github.hh112ux.platform.runtime;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import io.github.hh112ux.platform.catalog.ApplicationCapability;
import io.github.hh112ux.platform.catalog.CapabilityRelease;
import tools.jackson.databind.JsonNode;

public record RunSnapshot(UUID runId, String tenantId, String applicationId, String submittedBy,
                          String traceId, JsonNode input, RunMode mode, RunStatus status,
                          CapabilityRelease release, ApplicationCapability binding,
                          Instant deadlineAt, long leaseEpoch, String leaseOwner,
                          JsonNode output, JsonNode validation, Map<String, Object> usage, Map<String, Object> effects,
                          String outcome, String errorCode, String errorMessage, String progressMessage,
                          int progressPercent, long lastEventId, Instant createdAt, Instant completedAt,
                          long reservation, String currency, Instant issuedAt, Instant expiresAt, Long lastDeltaEventId) {
}
