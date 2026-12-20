package io.github.hh112ux.platform.catalog;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record BindingCandidateRequest(@NotBlank @Size(max = 160) String textModel,
                                      @NotBlank @Size(max = 160) String extractionModel,
                                      @NotBlank @Size(max = 24_000) String systemPrompt,
                                      @Min(32) @Max(8192) int maximumOutputTokens,
                                      @Min(1) @Max(100_000_000) long budgetLimit,
                                      @Min(1) @Max(100_000_000) long dailyBudgetLimit,
                                      @Min(5) @Max(300) int timeoutSeconds) {
}
