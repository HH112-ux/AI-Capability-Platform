package io.github.hh112ux.platform.knowledge;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record KnowledgeDocumentRequest(@NotBlank @Size(max = 512) String sourceKey,
                                       @NotBlank @Size(max = 1000) String title,
                                       @Size(max = 4000) String sourceUri,
                                       @NotBlank @Size(max = 1_000_000) String content) {
    public KnowledgeDocumentRequest {
        sourceUri = sourceUri == null ? "" : sourceUri;
    }
}
