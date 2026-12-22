package io.github.hh112ux.platform.knowledge.answers;

import java.net.URI;
import java.sql.DriverManager;
import java.nio.charset.StandardCharsets;
import org.flywaydb.core.Flyway;
import io.github.hh112ux.platform.knowledge.KnowledgeAcl;
import io.github.hh112ux.platform.knowledge.KnowledgeSearchRequest;
import io.github.hh112ux.platform.knowledge.retrieval.HybridRetrievalService;
import org.testcontainers.utility.DockerImageName;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import io.github.hh112ux.platform.inference.LocalEvidenceSelector;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.TestPostgresContainers;
import io.github.hh112ux.platform.knowledge.KnowledgeDocumentRequest;
import io.github.hh112ux.platform.knowledge.KnowledgeService;
import io.github.hh112ux.platform.knowledge.KnowledgeSpaceRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "platform.knowledge.embedding.mode=stub", "platform.security.mode=development", "platform.model.mode=stub", "platform.runtime.worker-enabled=false"
})
class KnowledgeAnswerIntegrationTest {
    private static final Caller ADMIN = new Caller("local-development-tenant", "product-a",
            "local-development:product-a", Set.of("knowledge.read", "knowledge.manage"));
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @Container
    static final PostgreSQLContainer POSTGRES = TestPostgresContainers.create(
            DockerImageName.parse(System.getProperty("knowledge.test.image", "postgres:18.6"))
                    .asCompatibleSubstituteFor("postgres"))
            .withDatabaseName("ai_platform")
            .withUsername("ai_platform_owner")
            .withPassword("owner-test-password")
            .withInitScripts(System.getProperty("knowledge.test.image") == null
                    ? new String[]{"db/test-roles.sql"} : new String[]{"db/test-roles.sql", "db/test-vector.sql"});

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry properties) throws Exception {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), "platform_migrator", "migrator-test-password")
                .schemas("public").target("10").load().migrate();
        try (var db = DriverManager.getConnection(POSTGRES.getJdbcUrl(), "platform_runtime", "runtime-test-password");
             var statement = db.createStatement();
             var fixture = KnowledgeAnswerIntegrationTest.class.getResourceAsStream("/db/v10-knowledge.sql")) {
            statement.execute(new String(fixture.readAllBytes(), StandardCharsets.UTF_8));
        }
        for (String version : List.of("13", "14")) {
            var migration = Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), "platform_migrator",
                    "migrator-test-password").schemas("public").target(version).load();
            migration.migrate();
            assertEquals(version, migration.info().current().getVersion().toString());
        }
        try (var db = DriverManager.getConnection(POSTGRES.getJdbcUrl(), "platform_migrator", "migrator-test-password");
             var statement = db.createStatement()) {
            statement.execute("create table platform_subject_access_latest (fixture_id integer)");
            var upgrade = Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), "platform_migrator",
                    "migrator-test-password").schemas("public").target("15").load();
            var failure = assertThrows(org.flywaydb.core.api.FlywayException.class, upgrade::migrate);
            assertTrue(failure.getMessage().contains("platform_subject_access_latest"));
            assertEquals("14", upgrade.info().current().getVersion().toString());
            try (var result = statement.executeQuery("select to_regclass('public.platform_subject_access_decisions') is null, "
                    + "(select count(*) from platform_runtime_work_metrics())")) {
                assertTrue(result.next());
                assertTrue(result.getBoolean(1));
                assertEquals(7, result.getInt(2));
            }
            statement.execute("drop table platform_subject_access_latest");
        }
        if (Boolean.getBoolean("knowledge.test.ollama")) {
            properties.add("platform.knowledge.embedding.mode", () -> "ollama");
            properties.add("platform.knowledge.embedding.model", () -> "embeddinggemma-2:740m");
            properties.add("platform.knowledge.embedding.key", () -> "");
        }
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", () -> "platform_runtime");
        properties.add("spring.datasource.password", () -> "runtime-test-password");
        properties.add("spring.flyway.user", () -> "platform_migrator");
        properties.add("spring.flyway.password", () -> "migrator-test-password");
        properties.add("spring.flyway.create-schemas", () -> "false");
        properties.add("spring.flyway.schemas", () -> "public");
    }

    @LocalServerPort int port;
    @Autowired KnowledgeService knowledge;
    @Autowired ObjectMapper mapper;

    @Autowired HybridRetrievalService retrieval;

    @Test
    void upgradePreservesApplicationIsolationAndActiveChunksAcrossWrites() {
        var other = new Caller(ADMIN.tenantId(), "product-b", "other", Set.of("knowledge.read"));
        var query = new KnowledgeSearchRequest("refund", 5);
        var first = knowledge.search(ADMIN, "legacy", query);
        assertEquals(1, first.size());
        assertEquals("product-a", first.getFirst().title());
        assertEquals(2, first.getFirst().indexRevision());
        var second = knowledge.search(other, "legacy", query);
        assertEquals(1, second.size());
        assertEquals("product-b", second.getFirst().title());
        assertEquals(1, retrieval.index(ADMIN, "legacy").inserted());
        knowledge.upsertDocument(ADMIN, "legacy", new KnowledgeDocumentRequest("new", "New", "", "shipment"));
        var reused = knowledge.search(ADMIN, "legacy", query).getFirst();
        assertEquals(3, reused.indexRevision());
        assertEquals(first.getFirst().chunkId(), reused.chunkId());
        assertEquals(1, retrieval.index(ADMIN, "legacy").inserted());
        assertEquals(second, knowledge.search(other, "legacy", query));
        knowledge.replaceAcl(ADMIN, "legacy", reused.documentId(), new KnowledgeAcl(false, Set.of()));
        knowledge.activateIndex(ADMIN, "legacy", 1,
                new io.github.hh112ux.platform.knowledge.KnowledgeIndexActivationRequest(3));
        assertTrue(knowledge.search(ADMIN, "legacy", query).isEmpty());
        knowledge.replaceAcl(ADMIN, "legacy", reused.documentId(), new KnowledgeAcl(true, Set.of()));
        assertEquals(1, knowledge.search(ADMIN, "legacy", query).getFirst().indexRevision());
    }

    @Test
    void fileAndVectorVisibilityFollowCurrentAclAcrossGenerations() throws Exception {
        String space = "files-" + UUID.randomUUID();
        knowledge.createSpace(ADMIN, new KnowledgeSpaceRequest(space, "policy"));
        String base = "http://localhost:" + port + "/api/v1/apps/product-a/";
        String text = "refund policy";
        String form = "--part\r\nContent-Disposition: form-data; name=\"file\"; filename=\"policy.md\"\r\n"
                + "Content-Type: text/markdown\r\n\r\n" + text + "\r\n--part--\r\n";
        var upload = HttpRequest.newBuilder(URI.create(base + "admin/knowledge/" + space + "/files?sourceKey=policy&restricted=true"))
                .header("Content-Type", "multipart/form-data; boundary=part")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build();
        var response = HTTP.send(upload, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        UUID id = UUID.fromString(mapper.readTree(response.body()).path("documentId").asString());
        var download = HttpRequest.newBuilder(URI.create(base + "knowledge/" + space + "/documents/" + id + "/file")).build();
        assertEquals(text, HTTP.send(download, HttpResponse.BodyHandlers.ofString()).body());
        var outsider = new Caller(ADMIN.tenantId(), ADMIN.applicationId(), "outsider", Set.of("knowledge.read"));
        assertTrue(knowledge.documents(outsider, space).isEmpty());
        assertEquals(1, retrieval.index(ADMIN, space).inserted());
        var query = new KnowledgeSearchRequest("refund", 5);
        var first = knowledge.search(ADMIN, space, query).getFirst();
        assertTrue(first.score() > 2, "Both retrieval branches should contribute");
        knowledge.upsertDocument(ADMIN, space, new KnowledgeDocumentRequest("other", "Other", "", "delivery"));
        assertEquals(1, retrieval.index(ADMIN, space).inserted());
        assertEquals(0, retrieval.index(ADMIN, space).processed());
        assertEquals(first.chunkId(), knowledge.search(ADMIN, space, query).getFirst().chunkId());
        var acl = HttpRequest.newBuilder(URI.create(base + "admin/knowledge/" + space + "/documents/" + id + "/acl"))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString("{\"applicationWide\":false,\"readers\":[\"allowed\"]}")).build();
        assertEquals(204, HTTP.send(acl, HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(404, HTTP.send(download, HttpResponse.BodyHandlers.ofString()).statusCode());
        assertTrue(knowledge.search(ADMIN, space, query).stream().noneMatch(hit -> id.equals(hit.documentId())));
        assertTrue(knowledge.documents(ADMIN, space).stream().noneMatch(doc -> id.equals(doc.documentId())));
        var reader = new Caller(ADMIN.tenantId(), ADMIN.applicationId(), "allowed", Set.of("knowledge.read"));
        assertEquals(id, knowledge.search(reader, space, query).getFirst().documentId());
        knowledge.replaceAcl(ADMIN, space, id, new KnowledgeAcl(false, Set.of()));
        assertTrue(knowledge.search(reader, space, query).stream().noneMatch(hit -> id.equals(hit.documentId())));
    }

    @Test
    void questionUsesCurrentVisibleRevisionAndRefusesAfterDeletion() throws Exception {
        String space = "answers-" + UUID.randomUUID();
        knowledge.createSpace(ADMIN, new KnowledgeSpaceRequest(space, "policy"));
        String path = "product-a/knowledge/" + space + "/answers";
        String question = "{\"question\":\"退款\"}";
        assertEquals(400, post(path, "{\"question\":\"退款\",\"topK\":21}").statusCode());
        for (int revision = 1; revision <= 2; revision++) {
            String source = "重要。  退款期限为" + revision + "天。";
            var doc = knowledge.upsertDocument(ADMIN, space, new KnowledgeDocumentRequest("policy", "Policy", "", source));
            var response = post(path, question);
            assertEquals(200, response.statusCode(), response.body());
            var answer = mapper.readTree(response.body());
            assertEquals("COMPLETE", answer.path("outcome").asString());
            var citation = answer.path("citations").get(0);
            assertEquals(doc.documentId().toString(), citation.path("documentId").asString());
            assertEquals(revision, citation.path("documentRevision").asInt());
            assertEquals(source.substring(citation.path("startOffset").asInt(), citation.path("endOffset").asInt()),
                    citation.path("quote").asString());
            assertEquals("[1] 退款期限为" + revision + "天。", answer.path("answer").asString());
        }
        assertEquals(404, post(path.replace("product-a", "product-b"), question).statusCode());
        knowledge.deleteDocument(ADMIN, space, "policy");
        var refused = mapper.readTree(post(path, question).body());
        assertEquals("INSUFFICIENT_EVIDENCE", refused.path("outcome").asString());
        assertTrue(refused.path("citations").isEmpty());
    }

    @Test
    void evaluationRequiresManagementAndReturnsMetricsWithoutSourceContents() throws Exception {
        String space = "evaluation-" + UUID.randomUUID();
        knowledge.createSpace(ADMIN, new KnowledgeSpaceRequest(space, "policies"));
        knowledge.upsertDocument(ADMIN, space, new KnowledgeDocumentRequest("policy", "Policy", "",
                "Cancellation is available before packing."));
        String path = "product-a/admin/knowledge/" + space + "/retrieval-evaluations";
        String body = """
                {"topK":5,"samples":[
                   {"query":"cancellation","expectedSourceKeys":["policy","other"]},
                   {"query":"cancellation","expectedSourceKeys":["another"]}
                ]}
                """;
        assertEquals(403, post(path.replace("product-a", "product-b"), body).statusCode());
        assertEquals(400, post(path, "{\"samples\":[{\"query\":\"x\",\"expectedSourceKeys\":[]}]}").statusCode());
        var response = post(path, body);
        assertEquals(200, response.statusCode(), response.body());
        var data = mapper.readTree(response.body());
        assertEquals(0.25, data.path("recallAtK").asDouble());
        assertEquals(0.5, data.path("mrrAtK").asDouble());
        assertEquals(0.5, data.path("hitRateAtK").asDouble());
        assertEquals(0, data.path("emptyResultRate").asDouble());
        assertFalse(response.body().contains("cancellation"));
        assertFalse(response.body().contains("packing"));
        assertFalse(response.body().contains("policy"));
    }

    @Test
    void comparisonRequiresCompleteVisibleCoverageAndDoesNotReturnContent() throws Exception {
        String key = "comparison-" + UUID.randomUUID();
        var space = knowledge.createSpace(ADMIN, new KnowledgeSpaceRequest(key, "fixture"));
        String path = "product-a/admin/knowledge/" + space.spaceKey() + "/retrieval-comparisons";
        String body = """
                {"topK":1,"samples":[{"query":"refund","expectedSourceKeys":["refund-policy"]},
                    {"query":"refund","expectedSourceKeys":["another"]}]}
                """;
        assertEquals(403, post(path.replace("product-a", "product-b"), body).statusCode());
        assertEquals(409, post(path, body).statusCode());
        knowledge.upsertDocument(ADMIN, key, new KnowledgeDocumentRequest("refund-policy", "Terms", "", "refund"));
        assertEquals(1, retrieval.index(ADMIN, key).inserted());
        var extra = knowledge.upsertDocument(ADMIN, key, new KnowledgeDocumentRequest("other", "Other", "", "shipment"));
        assertEquals(409, post(path, body).statusCode());
        knowledge.replaceAcl(ADMIN, key, extra.documentId(), new KnowledgeAcl(false, Set.of()));
        var response = post(path, body);
        assertEquals(200, response.statusCode(), response.body());
        assertFalse(response.body().contains("refund"));
        assertFalse(response.body().contains("shipment"));
        var data = mapper.readTree(response.body());
        assertFalse(data.path("embeddingModelId").asString("").isBlank());
        for (String mode : List.of("lexical", "hybrid")) {
            var result = data.path(mode);
            assertTrue(result.path("p95Millis").asDouble(-1) >= 0);
            assertEquals(2, result.path("sampleLatenciesMillis").size());
            var metrics = result.path("metrics");
            assertEquals(3, metrics.path("indexRevision").asInt());
            assertEquals(0.5, metrics.path("recallAtK").asDouble());
            assertEquals(0.5, metrics.path("mrrAtK").asDouble());
            assertEquals(2, metrics.path("results").size());
        }
    }

    @Test
    void committedRevocationDuringSelectionSuppressesTheInFlightAnswer() throws Exception {
        String key = "revoke-" + UUID.randomUUID();
        knowledge.createSpace(ADMIN, new KnowledgeSpaceRequest(key, "concurrent revocation"));
        String quote = "退款期限为7天。";
        var document = knowledge.upsertDocument(ADMIN, key, new KnowledgeDocumentRequest("terms", "Terms", "", quote));
        var reader = new Caller(ADMIN.tenantId(), ADMIN.applicationId(), "reader", Set.of("knowledge.read"));
        var started = new CountDownLatch(1);
        var released = new CountDownLatch(1);
        // Pause only inference. Search, permissions and both transactions use the real database.
        var selector = mock(LocalEvidenceSelector.class);
        when(selector.choose(eq("退款"), eq(List.of(quote)), any(Runnable.class))).thenAnswer(invocation -> {
            started.countDown();
            assertTrue(released.await(10, TimeUnit.SECONDS));
            return 1;
        });
        var service = new KnowledgeAnswerService(knowledge, selector);
        var request = new KnowledgeAnswerRequest("退款", 5, true);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var running = executor.submit(() -> service.answer(reader, key, request));
            try {
                assertTrue(started.await(10, TimeUnit.SECONDS), "Reader did not reach evidence selection");
                knowledge.replaceAcl(ADMIN, key, document.documentId(), new KnowledgeAcl(false, Set.of(ADMIN.subject())));
            } finally {
                released.countDown();
            }
            var result = running.get(10, TimeUnit.SECONDS);
            assertEquals("INSUFFICIENT_EVIDENCE", result.outcome());
            assertNull(result.answer());
            assertTrue(result.citations().isEmpty());
            assertEquals("COMPLETE", service.answer(ADMIN, key, new KnowledgeAnswerRequest("退款", 5, false)).outcome());
        }
    }

    private HttpResponse<String> post(String path, String json) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/apps/" + path))
                .header("Content-Type", "application/json")
                .timeout(Duration.ofSeconds(10))
                .POST(HttpRequest.BodyPublishers.ofString(json)).build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
