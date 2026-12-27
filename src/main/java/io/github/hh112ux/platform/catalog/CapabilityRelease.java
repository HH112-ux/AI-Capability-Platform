package io.github.hh112ux.platform.catalog;

import java.time.Instant;

public record CapabilityRelease(String capabilityId, int version, String name, String kind,
                                String inputSchema, String outputSchema, String executionPlan,
                                String contentHash, String releaseDescription, Instant releasedAt,
                                @com.fasterxml.jackson.annotation.JsonIgnore int contractVersion) {
    public CapabilityRelease(String capabilityId, int version, String name, String kind, String inputSchema,
                             String outputSchema, String executionPlan, String contentHash,
                             String releaseDescription, Instant releasedAt) {
        this(capabilityId, version, name, kind, inputSchema, outputSchema, executionPlan, contentHash,
                releaseDescription, releasedAt, 0);
    }
}
