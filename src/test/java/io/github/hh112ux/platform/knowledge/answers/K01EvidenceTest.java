package io.github.hh112ux.platform.knowledge.answers;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.knowledge.KnowledgeSearchResult;
import io.github.hh112ux.platform.knowledge.KnowledgeService;
import io.github.hh112ux.platform.knowledge.retrieval.QueryIdentifiers;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class K01EvidenceTest {
    @Test
    void requiresCompleteIdentifiersInTheCitedSentence() {
        assertEquals(Set.of("ax2", "b33"), QueryIdentifiers.in("设备Ax2 / B33 30 days AX2"));
        var wrong = hit("AX21 refund timing varies. AX2 is unrelated.");
        assertTrue(EvidenceExtractor.extract("AX2 refund timing", List.of(wrong), true).citations().isEmpty());
        var right = hit("Ax2 refund timing varies.");
        assertEquals("[1] Ax2 refund timing varies.",
                EvidenceExtractor.extract("AX2 refund timing", List.of(wrong, right), true).answer());
        assertTrue(EvidenceExtractor.extract("AX2 B33 refund timing", List.of(right), true).citations().isEmpty());
    }

    @Test
    void finalCheckIsIndependentOfRankingAndDoesNotMaskAccessErrors() {
        var knowledge = mock(KnowledgeService.class);
        var service = new KnowledgeAnswerService(knowledge, null);
        var caller = new Caller("tenant", "app", "reader", Set.of("knowledge.read"));
        var hit = hit("Refund timing varies.");
        when(knowledge.search(eq(caller), eq("space"), any())).thenReturn(List.of(hit));
        var forbidden = ApiException.forbidden("Denied");
        doThrow(ApiException.conflict("KNOWLEDGE_EVIDENCE_CHANGED", "Changed"))
                .doThrow(forbidden).when(knowledge).requireVisible(caller, "space", 2, List.of(hit.chunkId()));
        var request = new KnowledgeAnswerRequest("refund timing", 1, false);
        assertEquals(new KnowledgeAnswer("INSUFFICIENT_EVIDENCE", null, List.of()),
                service.answer(caller, "space", request));
        assertSame(forbidden, assertThrows(ApiException.class, () -> service.answer(caller, "space", request)));
    }

    private KnowledgeSearchResult hit(String text) {
        return new KnowledgeSearchResult(UUID.randomUUID(), UUID.randomUUID(), "doc", "doc", 1, 2,
                text, 0, text.length(), 1);
    }
}
