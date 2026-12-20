package io.github.hh112ux.platform.tools;

import java.time.Instant;
import java.util.UUID;

import tools.jackson.databind.JsonNode;

public record ToolInvocationResponse(UUID invocationId, String toolKey, int version, String status,
                                     JsonNode output, JsonNode validation, Integer providerStatus,
                                     String errorCode, String errorMessage, Instant startedAt,
                                     Instant completedAt) {
}
