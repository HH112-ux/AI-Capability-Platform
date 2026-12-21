package io.github.hh112ux.platform.knowledge.answers;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record KnowledgeAnswerRequest(@NotBlank @Size(max = 1000) String question,
                                     @Min(1) @Max(20) Integer topK, Boolean localSelection) {
    public KnowledgeAnswerRequest {
        topK = topK == null ? 5 : topK;
    }
}
