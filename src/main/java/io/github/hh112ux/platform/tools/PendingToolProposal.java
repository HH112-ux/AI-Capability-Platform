package io.github.hh112ux.platform.tools;

import java.time.Instant;
import java.util.UUID;

public record PendingToolProposal(UUID proposalId, String toolKey, int toolVersion, String requestedBy,
                                  String target, Instant createdAt, Instant expiresAt) {
}
