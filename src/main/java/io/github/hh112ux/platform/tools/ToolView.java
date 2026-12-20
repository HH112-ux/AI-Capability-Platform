package io.github.hh112ux.platform.tools;

import java.time.Instant;
import java.util.UUID;

import tools.jackson.databind.JsonNode;

public record ToolView(UUID toolId, String toolKey, int version, String name, String description,
                       ToolEffect effect, String endpoint, JsonNode inputSchema, JsonNode outputSchema,
                       int timeoutSeconds, int maxResponseCharacters, String status,
                       String createdBy, Instant createdAt, Instant updatedAt) {
}
