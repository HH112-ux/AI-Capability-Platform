package io.github.hh112ux.platform.catalog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

class BindingHistoryTest {
    private BindingHistory.Receipt receipt(int version, String id, int revision, String status) {
        return new BindingHistory.Receipt(version, id, revision, status, "hash", "model", "model",
                128, 1000, 2000, 30, Instant.EPOCH.plusSeconds(revision));
    }

    @Test
    void promotionCanActivateAnOlderBindingIdAfterAnotherVersion() {
        var first = receipt(1, "1", 1, "SUPERSEDED");
        var promoted = receipt(1, "2", 3, "ACTIVE");
        var pending = receipt(1, "3", 2, "CANDIDATE");
        var second = receipt(2, "1", 2, "SUPERSEDED");
        var result = BindingHistory.from(List.of(first, promoted, pending, second));
        assertTrue(result.historyComplete());
        assertEquals(promoted, result.current());
        assertEquals(List.of(pending, second, first), result.history());
    }

    @Test
    void candidateCannotFillAnActivationGapAcrossVersions() {
        var result = BindingHistory.from(List.of(receipt(1, "1", 1, "SUPERSEDED"),
                receipt(1, "2", 2, "CANDIDATE"), receipt(3, "1", 3, "ACTIVE")));
        assertFalse(result.historyComplete());
        assertEquals(2, result.history().size());
    }

    @Test
    void contiguousActivationNumbersDoNotExcuseMissingBindingIdsOrDisabledRecords() {
        var current = receipt(1, "3", 2, "ACTIVE");
        assertFalse(BindingHistory.from(List.of(receipt(1, "1", 1, "SUPERSEDED"), current)).historyComplete());
        assertFalse(BindingHistory.from(List.of(receipt(1, "1", 1, "DISABLED"),
                receipt(2, "1", 2, "ACTIVE"))).historyComplete());
    }
}
