package io.github.hh112ux.platform.knowledge;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record KnowledgeSearchRequest(@NotBlank @Size(max = 1000) String query,
                                     @Min(1) @Max(50) int topK) {
    public KnowledgeSearchRequest {
        topK = topK <= 0 ? 10 : topK;
    }
}
