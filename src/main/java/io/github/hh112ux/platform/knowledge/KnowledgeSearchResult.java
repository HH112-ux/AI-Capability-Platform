package io.github.hh112ux.platform.knowledge;

import java.util.UUID;

public record KnowledgeSearchResult(UUID chunkId, UUID documentId, String sourceKey, String title,
                                    int documentRevision, long indexRevision, String text,
                                    int startOffset, int endOffset, double score) {
}
