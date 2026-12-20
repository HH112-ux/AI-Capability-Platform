package io.github.hh112ux.platform.catalog;

import java.util.UUID;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

public record BindingPromotionRequest(@Min(1) long candidateBindingRevision,
                                      @NotNull UUID evaluationRunId,
                                      @Min(1) int expectedCurrentRevision) {
}
