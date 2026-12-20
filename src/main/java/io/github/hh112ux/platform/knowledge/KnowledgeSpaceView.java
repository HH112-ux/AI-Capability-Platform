package io.github.hh112ux.platform.knowledge;

import java.time.Instant;
import java.util.UUID;

public record KnowledgeSpaceView(UUID spaceId, String spaceKey, String description,
                                 long activeIndexRevision, Instant createdAt, Instant updatedAt) {
}
