package io.github.hh112ux.platform.catalog;

import java.time.Instant;

public record CapabilityRelease(String capabilityId, int version, String name, CapabilityKind kind,
                                String inputSchema, String outputSchema, String executionPlan,
                                String contentHash, String releaseDescription, Instant releasedAt) {
}
