package io.github.hh112ux.platform.knowledge;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record KnowledgeSearchRequest(@NotBlank @Size(max = 1000) String query,
                                     @Min(1) @Max(50) Integer topK) {
    public KnowledgeSearchRequest {
        topK = topK == null ? 10 : topK;
    }
}
