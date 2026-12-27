package io.github.hh112ux.platform.runtime;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import tools.jackson.databind.JsonNode;

public record RunResponse(UUID runId, RunStatus status, String outcome, String traceId,
                          String capabilityId, int capabilityVersion, long bindingRevision,
                          String contractHash, JsonNode output, JsonNode validation,
                          Map<String, Object> usage, Map<String, Object> effects,
                          String errorCode, String errorMessage,
                          String progressMessage, int progressPercent, long lastEventId,
                          Instant createdAt, Instant completedAt, Long lastDeltaEventId) {
}
