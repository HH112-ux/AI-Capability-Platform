package io.github.hh112ux.platform.knowledge;

import java.time.Instant;
import java.util.UUID;

public record KnowledgeDocumentView(UUID documentId, String sourceKey, String title,
                                    String sourceUri, String status, int revision,
                                    String contentHash, Instant createdAt, Instant updatedAt) {
}
