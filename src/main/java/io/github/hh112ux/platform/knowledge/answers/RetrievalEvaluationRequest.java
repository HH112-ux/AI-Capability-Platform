package io.github.hh112ux.platform.knowledge.answers;

import java.util.List;
import java.util.Set;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record RetrievalEvaluationRequest(
        @Min(1) @Max(50) Integer topK,
        @NotNull @Size(min = 1, max = 20) List<@NotNull @Valid Sample> samples) {

    public RetrievalEvaluationRequest {
        topK = topK == null ? 10 : topK;
    }

    public record Sample(@NotBlank @Size(max = 1000) String query,
                         @NotNull @Size(min = 1, max = 50) Set<@NotBlank @Size(max = 512) String> expectedSourceKeys) {
    }
}
