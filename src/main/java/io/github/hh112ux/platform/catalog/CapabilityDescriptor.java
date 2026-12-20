package io.github.hh112ux.platform.catalog;

import java.util.List;

import tools.jackson.databind.JsonNode;

public record CapabilityDescriptor(String capabilityId, int version, String name, CapabilityKind kind,
                                   String contractHash, JsonNode inputSchema, JsonNode outputSchema,
                                   List<String> outcomes, int maximumOutputTokens,
                                   int maximumInputCharacters, int timeoutSeconds) {
}
