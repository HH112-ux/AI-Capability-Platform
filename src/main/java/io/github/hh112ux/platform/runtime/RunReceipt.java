package io.github.hh112ux.platform.runtime;

import java.net.URI;
import java.time.Instant;
import java.util.UUID;

public record RunReceipt(UUID runId, RunStatus status, URI location, URI events, Instant createdAt) {
}
