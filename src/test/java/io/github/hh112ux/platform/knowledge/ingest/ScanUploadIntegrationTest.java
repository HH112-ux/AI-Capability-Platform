package io.github.hh112ux.platform.knowledge.ingest;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.knowledge.KnowledgeAcl;
import io.github.hh112ux.platform.knowledge.KnowledgeIndexActivationRequest;
import io.github.hh112ux.platform.knowledge.KnowledgeSearchRequest;
import io.github.hh112ux.platform.knowledge.answers.KnowledgeAnswerRequest;
import io.github.hh112ux.platform.knowledge.answers.KnowledgeAnswerService;
import io.github.hh112ux.platform.knowledge.KnowledgeService;
import io.github.hh112ux.platform.knowledge.KnowledgeSpaceRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.mock.web.MockMultipartFile;

@EnabledIfSystemProperty(named = "k02.port", matches = "[0-9]+")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1", "platform.storage.provider=postgres",
        "platform.knowledge.scan.mode=disabled", "platform.knowledge.embedding.mode=disabled",
        "platform.knowledge.parser.socket=", "platform.idp-sync.enabled=false",
        "spring.datasource.url=jdbc:postgresql://127.0.0.1:${k02.port}/ai_platform",
        "spring.datasource.username=platform_runtime", "spring.datasource.password=runtime-test-password",
        "spring.flyway.user=platform_migrator", "spring.flyway.password=migrator-test-password",
        "spring.flyway.create-schemas=false", "spring.flyway.schemas=public",
        "platform.security.mode=development", "platform.model.mode=stub", "platform.runtime.worker-enabled=false",
        "platform.ingestion.enabled=true", "platform.ingestion.poll-interval=PT0.1S",
        "platform.knowledge.parser.timeout=60s", "platform.knowledge.parser.ocr-executable=${k02.vision}"
})
class ScanUploadIntegrationTest {
    @LocalServerPort int port;
    @Autowired KnowledgeUploadTaskService tasks;
    @Autowired KnowledgeService knowledge;
    @Autowired KnowledgeAnswerService answers;
    @Autowired KnowledgeFileService files;
    @Autowired IsolatedFileParser parser;

    private final Caller owner = new Caller("local-development-tenant", "product-a", "scan-owner",
            Set.of("knowledge.manage", "knowledge.read"));
    private final String space = "scan-" + UUID.randomUUID().toString().substring(0, 8);
    private final HttpClient client = HttpClient.newHttpClient();

    @Test
    void retryPublishesOneRevisionWithLiveAclAndCitationRanges() throws Exception {
        knowledge.createSpace(owner, new KnowledgeSpaceRequest(space, "synthetic scan"));
        byte[] pdf = ScanFixture.pdf(ScanFixture.FIRST, "", ScanFixture.LAST);
        var file = new MockMultipartFile("file", "scan.pdf", "application/pdf", pdf);
        // Simulate the pre-OCR worker, then retry the same input with the helper available.
        parser.configureOcr("");
        var job = tasks.create(owner, space, "policy", "Policy", true, file, "scan");
        var failed = await(job.taskId());
        assertEquals("FAILED", failed.status());
        assertEquals("INVALID_KNOWLEDGE_FILE", failed.errorCode());
        assertNull(failed.documentId());
        assertTrue(knowledge.documents(owner, space).isEmpty());
        // An unavailable executable must use the existing transient failure/backoff path.
        parser.configureOcr(System.getProperty("k02.vision") + ".missing");
        tasks.retry(owner, space, job.taskId());
        Instant deadline = Instant.now().plusSeconds(10);
        var queued = tasks.get(owner, space, job.taskId());
        while (!queued.retryable() && Instant.now().isBefore(deadline)) {
            Thread.sleep(100);
            queued = tasks.get(owner, space, job.taskId());
        }
        parser.configureOcr(System.getProperty("k02.vision"));
        assertEquals("QUEUED", queued.status());
        assertEquals("PARSER_UNAVAILABLE", queued.errorCode());
        assertNull(queued.documentId());
        var done = await(job.taskId());
        assertEquals(2, done.attempts());
        assertEquals("SUCCEEDED", done.status(), done.errorCode());
        assertEquals(1, done.documentRevision());
        assertEquals(done.taskId(), tasks.create(owner, space, "policy", "Policy", true, file, "scan").taskId());
        var id = done.documentId();
        assertArrayEquals(pdf, files.download(owner, space, id).bytes());
        String path = "/product-a/knowledge/" + space + "/documents/" + id + "/revisions/1/pages";
        assertEquals(404, get(path).statusCode());
        knowledge.replaceAcl(owner, space, id, new KnowledgeAcl(false, Set.of(owner.subject(), "local-development:product-a")));
        var all = get(path);
        assertEquals(200, all.statusCode(), all.body());
        assertEquals("no-store", all.headers().firstValue("cache-control").orElseThrow());
        assertTrue(all.body().contains(ScanFixture.FIRST));
        assertTrue(all.body().contains(ScanFixture.LAST));
        assertTrue(all.body().contains("\"lowQuality\":true"));
        assertEquals(404, get(path.replace("product-a", "product-b")).statusCode());
        assertEquals(404, get(path.replace("/1/pages", "/2/pages")).statusCode());
        var reader = new Caller(owner.tenantId(), owner.applicationId(), "local-development:product-a",
                Set.of("knowledge.read"));
        var request = new KnowledgeAnswerRequest("Warranty", 1, false);
        var match = answers.answer(reader, space, request).citations().getFirst();
        assertEquals(id, match.documentId());
        assertEquals(done.documentRevision(), match.documentRevision());
        String fullText = ScanFixture.FIRST + "\f\f" + ScanFixture.LAST + "\f";
        assertEquals(match.quote(), fullText.substring(match.startOffset(), match.endOffset()));
        String quotePath = path + "?startOffset=" + match.startOffset() + "&endOffset=" + match.endOffset();
        var quote = get(quotePath);
        assertEquals(200, quote.statusCode());
        assertTrue(quote.body().contains(ScanFixture.LAST));
        int start = match.startOffset() + match.quote().indexOf("Warranty");
        var citation = get(path + "?startOffset=" + start + "&endOffset=" + (start + 8));
        assertEquals(200, citation.statusCode());
        assertTrue(citation.body().contains("\"pageNumber\":3"));
        assertTrue(citation.body().contains("\"pageStartOffset\":0"));
        assertTrue(citation.body().contains("\"pageEndOffset\":8"));
        assertFalse(citation.body().contains(ScanFixture.FIRST));
        System.out.printf("K02 %s/%s -> %s/%s -> %s attempt=%d revision=%d%n",
                failed.status(), failed.errorCode(), queued.status(), queued.errorCode(), done.status(),
                done.attempts(), done.documentRevision());
        System.out.println("K02 pages " + all.body());
        System.out.println("K02 quote [" + match.startOffset() + "," + match.endOffset() + ") " + quote.body());
        System.out.println("K02 Warranty " + citation.body());
        assertEquals(400, get(path + "?startOffset=1").statusCode());
        knowledge.replaceAcl(owner, space, id, new KnowledgeAcl(false, Set.of(owner.subject())));
        assertEquals(404, get(path).statusCode());
        var denied = get(quotePath);
        assertEquals(404, denied.statusCode());
        assertFalse(denied.body().contains(ScanFixture.LAST));
        var refused = answers.answer(reader, space, request);
        assertEquals("INSUFFICIENT_EVIDENCE", refused.outcome());
        assertNull(refused.answer());
        assertTrue(refused.citations().isEmpty());
        knowledge.replaceAcl(owner, space, id, new KnowledgeAcl(true, Set.of()));
        assertEquals(200, get(path).statusCode());
        knowledge.deleteDocument(owner, space, "policy");
        assertEquals(404, get(path).statusCode());
        assertHidden(reader, request, quotePath);
        knowledge.activateIndex(owner, space, match.indexRevision(),
                new KnowledgeIndexActivationRequest(match.indexRevision() + 1));
        assertHidden(reader, request, quotePath);
        System.out.println("K02 deleted and old index restored: no pages, hits or citations");
        System.out.println("K02 restricted=404 grant=200 otherApp=404 wrongRevision=404 revoke=404/no-citations restore=200 delete=404");
    }

    private void assertHidden(Caller reader, KnowledgeAnswerRequest request, String path) throws Exception {
        var response = get(path);
        assertEquals(404, response.statusCode());
        assertFalse(response.body().contains(ScanFixture.LAST));
        assertTrue(knowledge.search(reader, space, new KnowledgeSearchRequest(request.question(), 3)).isEmpty());
        var result = answers.answer(reader, space, request);
        assertNull(result.answer());
        assertTrue(result.citations().isEmpty());
    }

    @Test
    void bilingualCitationAcrossEmptyPage() throws Exception {
        knowledge.createSpace(owner, new KnowledgeSpaceRequest(space, "synthetic bilingual"));
        String label = "退款期限为十四天内";
        var file = new MockMultipartFile("file", "bilingual.pdf", "application/pdf",
                ScanFixture.pdf(label, "", ScanFixture.LAST));
        var done = await(tasks.create(owner, space, "bilingual", null, false, file, "mixed").taskId());
        assertEquals("SUCCEEDED", done.status());
        String path = "/product-a/knowledge/" + space + "/documents/" + done.documentId() + "/revisions/1/pages";
        var all = get(path);
        assertEquals(200, all.statusCode());
        var pages = new tools.jackson.databind.ObjectMapper().readTree(all.body());
        assertEquals(3, pages.size());
        String first = pages.get(0).get("text").asString();
        assertEquals(label, first.replace(" ", ""));
        assertEquals("", pages.get(1).get("text").asString());
        assertTrue(pages.get(1).get("lowQuality").asBoolean());
        String full = first + "\f\f" + ScanFixture.LAST + "\f";
        for (String question : new String[]{"退款期限", "Warranty"}) {
            var citation = answers.answer(owner, space, new KnowledgeAnswerRequest(question, 1, false))
                    .citations().getFirst();
            assertEquals(done.documentId(), citation.documentId());
            assertEquals(full.substring(citation.startOffset(), citation.endOffset()), citation.quote());
            assertTrue(citation.quote().replace(" ", "").contains(question));
            System.out.printf("K02 bilingual %s index=%d range=[%d,%d)%n", question, citation.indexRevision(),
                    citation.startOffset(), citation.endOffset());
        }
        var range = get(path + "?startOffset=1&endOffset=" + (first.length() + 10));
        assertEquals(200, range.statusCode());
        var selected = new tools.jackson.databind.ObjectMapper().readTree(range.body());
        assertEquals(2, selected.size());
        assertEquals(1, selected.get(0).get("pageNumber").asInt());
        assertEquals(1, selected.get(0).at("/citation/pageStartOffset").asInt());
        assertEquals(first.length(), selected.get(0).at("/citation/pageEndOffset").asInt());
        assertEquals(3, selected.get(1).get("pageNumber").asInt());
        assertEquals(0, selected.get(1).at("/citation/pageStartOffset").asInt());
        assertEquals(8, selected.get(1).at("/citation/pageEndOffset").asInt());
    }

    @Test
    void regularUploadRetainsOriginalAndHasNoScanPages() throws Exception {
        knowledge.createSpace(owner, new KnowledgeSpaceRequest(space, "synthetic text"));
        byte[] bytes = "Ordinary text with a form feed\f".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var file = new MockMultipartFile("file", "ordinary.txt", "text/plain", bytes);
        var job = tasks.create(owner, space, "ordinary", null, false, file, "plain");
        var done = await(job.taskId());
        assertEquals("SUCCEEDED", done.status());
        assertArrayEquals(bytes, files.download(owner, space, done.documentId()).bytes());
        assertEquals(404, get("/product-a/knowledge/" + space + "/documents/" + done.documentId()
                + "/revisions/1/pages").statusCode());
    }

    private HttpResponse<String> get(String path) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/apps" + path))
                .timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private KnowledgeUploadTaskService.UploadTaskView await(UUID id) throws InterruptedException {
        Instant deadline = Instant.now().plusSeconds(75);
        do {
            var current = tasks.get(owner, space, id);
            if (Set.of("SUCCEEDED", "FAILED", "CANCELLED").contains(current.status())) return current;
            Thread.sleep(100);
        } while (Instant.now().isBefore(deadline));
        throw new AssertionError("Upload timed out: " + tasks.get(owner, space, id).status());
    }
}
