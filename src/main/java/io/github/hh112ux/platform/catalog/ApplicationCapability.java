package io.github.hh112ux.platform.catalog;

import java.time.Instant;

public record ApplicationCapability(String applicationId, String capabilityId, int version,
                                    long bindingRevision, String status, String contentHash,
                                    String contractHash, String textModel, String extractionModel,
                                    String systemPrompt, int maximumOutputTokens,
                                    long budgetLimit, long dailyBudgetLimit, long dailyBudgetSpent,
                                    int timeoutSeconds, int revision, Instant activatedAt,
                                    String activatedBy) {
}
