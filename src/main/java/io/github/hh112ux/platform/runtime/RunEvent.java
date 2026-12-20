package io.github.hh112ux.platform.runtime;

import java.util.UUID;

import tools.jackson.databind.JsonNode;

public record RunEvent(UUID runId, long sequence, String type, JsonNode data) {
}
