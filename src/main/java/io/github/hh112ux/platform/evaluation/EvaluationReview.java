package io.github.hh112ux.platform.evaluation;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record EvaluationReview(@NotNull Verdict verdict, @NotBlank @Size(max = 1000) String reason) {
    public enum Verdict { ACCEPT, REJECT }
}
