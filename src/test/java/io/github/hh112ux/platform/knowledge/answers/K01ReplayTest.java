package io.github.hh112ux.platform.knowledge.answers;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.knowledge.KnowledgeAcl;
import io.github.hh112ux.platform.knowledge.KnowledgeDocumentRequest;
import io.github.hh112ux.platform.knowledge.KnowledgeDocumentView;
import io.github.hh112ux.platform.knowledge.KnowledgeIndexActivationRequest;
import io.github.hh112ux.platform.knowledge.KnowledgeSearchRequest;
import io.github.hh112ux.platform.knowledge.KnowledgeService;
import io.github.hh112ux.platform.knowledge.KnowledgeSpaceRequest;
import io.github.hh112ux.platform.knowledge.retrieval.HybridRetrievalService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@EnabledIfSystemProperty(named = "k01.port", matches = "[0-9]+")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1", "platform.knowledge.embedding.mode=stub", "platform.security.mode=development",
        "platform.model.mode=stub", "platform.runtime.worker-enabled=false",
        "spring.datasource.url=jdbc:postgresql://127.0.0.1:${k01.port}/ai_platform",
        "spring.datasource.username=platform_runtime", "spring.datasource.password=runtime-test-password",
        "spring.flyway.user=platform_migrator", "spring.flyway.password=migrator-test-password",
        "spring.flyway.create-schemas=false", "spring.flyway.schemas=public"
})
class K01ReplayTest {
    private static final Caller ADMIN = new Caller("local-development-tenant", "product-a", "owner",
            Set.of("knowledge.read", "knowledge.manage"));
    private static final Caller READER = new Caller(ADMIN.tenantId(), ADMIN.applicationId(), "reader", Set.of("knowledge.read"));
    private static final String SPACE = "k01";
    private static final String CURRENT = "Orchid renewal window lasts nine days.";
    private static final String MIXED = "设备AX92运行正常。";
    private static final String PRIVATE = "Lunar access code is blue.";
    private final List<String> rows = new ArrayList<>();
    private final AtomicReference<Runnable> afterSearch = new AtomicReference<>();
    @MockitoSpyBean KnowledgeService knowledge;
    @Autowired KnowledgeAnswerService answers;
    @Autowired HybridRetrievalService retrieval;

    @Test
    void labelledQuestions() throws Exception {
        rows.add("case\tquestion\tk\treaderAccess\texpectedOutcome\texpectedSource\texpectedDocRev\tactiveIndex\texpectedQuote\tsearchHits\toutcome\tcitations\thit\tquote\tfresh\trefusal");
        knowledge.createSpace(ADMIN, new KnowledgeSpaceRequest(SPACE, ""));
        var mixed = put("device", "🙂 前言。  " + MIXED);
        check("mixed", "What is AX92?", 1, "public", mixed, 2, MIXED);
        put("old", "Orchid renewal window lasts three days.");
        put("other", "Orchid scheduling details vary.");
        retrieval.index(ADMIN, SPACE);
        var latest = put("old", CURRENT);
        assertEquals(2, latest.revision());
        check("partial", "Orchid renewal window", 1, "public", latest, 5, CURRENT);
        retrieval.index(ADMIN, SPACE);
        check("reindexed", "Orchid renewal window", 1, "public", latest, 5, CURRENT);
        check("unknown", "Polar expeditions", 3, "public", null, 5, null);
        var plan = put("plans", "ZX31 refund timing is seven days.");
        put("timing", "ZX32 refund timing is five working days.");
        retrieval.index(ADMIN, SPACE);
        check("specific", "ZX31 refund timing", 3, "public", plan, 7, "ZX31 refund timing is seven days.");
        check("missing", "ZX39 refund timing", 3, "public", null, 7, null);
        var secret = put("restricted", PRIVATE);
        acl(secret, "reader", "owner");
        retrieval.index(ADMIN, SPACE);
        check("granted", "Lunar access code", 3, "granted", secret, 8, PRIVATE);

        // Commit a change precisely between the real search and the extractive response.
        doAnswer(invocation -> {
            Object result = invocation.callRealMethod();
            var change = afterSearch.getAndSet(null);
            if (change != null) change.run();
            return result;
        }).when(knowledge).search(eq(READER), eq(SPACE), any());
        afterSearch.set(() -> acl(secret, "owner"));
        check("revoke-flight", "Lunar access code", 3, "revoked", null, 8, null);
        check("revoked", "Lunar access code", 3, "revoked", null, 8, null);
        acl(secret, "reader", "owner");
        afterSearch.set(() -> knowledge.activateIndex(ADMIN, SPACE, 4, new KnowledgeIndexActivationRequest(8)));
        check("rollback-flight", "Orchid renewal window", 1, "superseded", null, 4, null);
        check("rollback", "Orchid renewal window", 1, "superseded", null, 4, null);
        knowledge.activateIndex(ADMIN, SPACE, 8, new KnowledgeIndexActivationRequest(4));
        check("restored", "Lunar access code", 3, "granted", secret, 8, PRIVATE);
        afterSearch.set(() -> knowledge.deleteDocument(ADMIN, SPACE, "restricted"));
        check("delete-flight", "Lunar access code", 3, "deleted", null, 9, null);
        check("deleted", "Lunar access code", 3, "deleted", null, 9, null);
        knowledge.activateIndex(ADMIN, SPACE, 8, new KnowledgeIndexActivationRequest(9));
        check("deleted-rollback", "Lunar access code", 3, "deleted", null, 8, null);
        Files.write(Path.of("target/k01.tsv"), rows);
        if (Boolean.getBoolean("platform.knowledge.k01-enabled")) {
            for (String row : rows) assertFalse(row.contains("\tfalse"), row);
        }
    }

    private KnowledgeDocumentView put(String key, String text) {
        return knowledge.upsertDocument(ADMIN, SPACE, new KnowledgeDocumentRequest(key, key, "", text));
    }

    private void acl(KnowledgeDocumentView doc, String... readers) {
        knowledge.replaceAcl(ADMIN, SPACE, doc.documentId(), new KnowledgeAcl(false, Set.of(readers)));
    }

    private void check(String id, String question, int k, String access, KnowledgeDocumentView expected,
                       long index, String quote) {
        var result = answers.answer(READER, SPACE, new KnowledgeAnswerRequest(question, k, false));
        assertNull(afterSearch.get());
        var query = new KnowledgeSearchRequest(question, k);
        var hits = knowledge.search(READER, SPACE, query);
        var lexical = retrieval.lexical(READER, SPACE, query);
        assertEquals(index, knowledge.spaces(READER).getFirst().activeIndexRevision());
        for (var branch : List.of(hits, lexical)) {
            for (var hit : branch) {
                assertEquals(index, hit.indexRevision());
                if (!access.equals("granted")) assertNotEquals("restricted", hit.sourceKey());
                if (access.equals("superseded")) assertNotEquals("old", hit.sourceKey());
            }
        }
        boolean positive = expected != null;
        var citations = result.citations();
        boolean hit = positive && hits.stream().anyMatch(h -> h.documentId().equals(expected.documentId()));
        boolean exact = positive && citations.size() == 1 && result.outcome().equals("COMPLETE")
                && ("[1] " + quote).equals(result.answer()) && citations.stream().allMatch(c ->
                c.number() == 1 && c.sourceKey().equals(expected.sourceKey()) && c.title().equals(expected.title())
                && c.documentId().equals(expected.documentId()) && c.quote().equals(quote)
                && c.startOffset() == (quote.equals(MIXED) ? "🙂 前言。  ".length() : 0)
                && c.endOffset() == c.startOffset() + quote.length()
                && hits.stream().anyMatch(h -> h.chunkId().equals(c.chunkId()) && h.documentId().equals(c.documentId())
                && c.startOffset() >= h.startOffset() && c.endOffset() <= h.endOffset()
                && h.text().substring(c.startOffset() - h.startOffset(), c.endOffset() - h.startOffset()).equals(quote)));
        boolean fresh = citations.stream().allMatch(c -> c.indexRevision() == index
                && hits.stream().anyMatch(h -> h.chunkId().equals(c.chunkId())
                        && h.documentRevision() == c.documentRevision() && h.documentId().equals(c.documentId())))
                && (!positive || hit && citations.stream().anyMatch(c -> c.documentId().equals(expected.documentId())
                        && c.documentRevision() == expected.revision()));
        boolean refused = result.outcome().equals("INSUFFICIENT_EVIDENCE") && result.answer() == null && citations.isEmpty();
        if (!Boolean.getBoolean("k01.baseline") && id.endsWith("-flight")) assertTrue(refused, id);
        rows.add(String.join("\t", id, question, "" + k, access, positive ? "COMPLETE" : "INSUFFICIENT_EVIDENCE",
                positive ? expected.sourceKey() : "-",
                positive ? "" + expected.revision() : "-", "" + index, positive ? quote : "-",
                hits.stream().map(h -> h.sourceKey() + ":" + h.documentRevision()).toList().toString(), result.outcome(),
                citations.stream().map(c -> c.sourceKey() + ":" + c.documentRevision() + "@" + c.indexRevision()
                        + "[" + c.startOffset() + "," + c.endOffset() + ") " + c.quote()).toList().toString(),
                positive ? "" + hit : "-", positive ? "" + exact : "-", "" + fresh, positive ? "-" : "" + refused));
    }
}
