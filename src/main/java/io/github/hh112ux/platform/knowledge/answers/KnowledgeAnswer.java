package io.github.hh112ux.platform.knowledge.answers;

import java.util.List;
import java.util.UUID;

public record KnowledgeAnswer(String outcome, String answer, List<Citation> citations) {
    public record Citation(int number, UUID chunkId, UUID documentId, String sourceKey, String title,
                           int documentRevision, long indexRevision, int startOffset, int endOffset, String quote) {
    }
}
