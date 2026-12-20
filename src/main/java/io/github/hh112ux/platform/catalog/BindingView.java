package io.github.hh112ux.platform.catalog;

import java.time.Instant;

public record BindingView(long bindingRevision, int revision, String status, String contractHash, String textModel,
                          String extractionModel, int maximumOutputTokens, long budgetLimit,
                          long dailyBudgetLimit, long dailyBudgetSpent, int timeoutSeconds,
                          Instant updatedAt, String updatedBy) {
}
