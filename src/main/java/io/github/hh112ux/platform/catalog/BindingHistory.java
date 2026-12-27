package io.github.hh112ux.platform.catalog;

import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

/** The active revision spans versions. Binding IDs are local to a version. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record BindingHistory(Receipt current, List<Receipt> history, boolean historyComplete) {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Receipt(int version, String bindingRevision, int revision, String status, String contractHash,
                          String textModel, String extractionModel, int maximumOutputTokens, long budgetLimit,
                          long dailyBudgetLimit, int timeoutSeconds, Instant activatedAt) {}

    static BindingHistory from(List<Receipt> receipts) {
        var perVersion = new HashMap<Integer, Long>();
        var activated = new HashSet<Integer>();
        Receipt current = null;
        boolean complete = true;
        // SQL returns each version in binding ID order. Promotion can reorder activations.
        for (var receipt : receipts) {
            long expected = perVersion.merge(receipt.version(), 1L, Long::sum);
            complete &= Long.toString(expected).equals(receipt.bindingRevision());
            if ("CANDIDATE".equals(receipt.status())) continue; // Its revision is provisional.
            complete &= activated.add(receipt.revision());
            if ("ACTIVE".equals(receipt.status())) {
                complete &= current == null;
                current = receipt;
            } else if (!"SUPERSEDED".equals(receipt.status())) {
                complete = false;
            }
        }
        // Exactly one activation per revision, from 1 through the current revision.
        complete &= current != null && current.revision() == activated.size()
                && activated.stream().allMatch(rev -> rev > 0 && rev <= activated.size());
        var history = receipts.stream().filter(r -> !"ACTIVE".equals(r.status()))
                .sorted(Comparator.comparing(Receipt::activatedAt).reversed()).toList();
        return new BindingHistory(current, history, complete);
    }
}
