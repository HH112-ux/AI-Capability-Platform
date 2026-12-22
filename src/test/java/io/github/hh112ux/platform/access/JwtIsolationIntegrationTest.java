package io.github.hh112ux.platform.access;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import io.github.hh112ux.platform.TestPostgresContainers;
import org.junit.jupiter.api.AfterAll;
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
        "platform.security.mode=jwt", "platform.security.audience=platform-test",
        "platform.model.mode=stub", "platform.knowledge.embedding.mode=disabled",
        "platform.runtime.worker-enabled=false"
})
class JwtIsolationIntegrationTest {
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final String APP = "/api/v1/apps/product-a/";
    private static final String SPACES = APP + "knowledge/spaces";
    private static final String IDP_PATH = "/api/v1/integrations/idp/revocation-events";
    private static final String IDP_KEY = "fixture-active";
    private static final String IDP_PREVIOUS_KEY = "fixture-previous";
    private static final String IDP_SECRET = "integration-test-active-signing-secret-0001";
    private static final String IDP_PREVIOUS_SECRET = "integration-test-previous-signing-secret-02";
    private static HttpServer provider;
    private static String issuer;
    private static volatile RSAKey key;

    @Container
    static final PostgreSQLContainer DB = TestPostgresContainers.create("postgres:18.6")
            .withDatabaseName("ai_platform").withUsername("ai_platform_owner")
            .withPassword("owner-test-password").withInitScript("db/test-roles.sql");

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) throws Exception {
        key = new RSAKeyGenerator(2048).keyID("fixture").generate();
        provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        issuer = "http://127.0.0.1:" + provider.getAddress().getPort();
        json("/.well-known/openid-configuration", () -> """
                {"issuer":"%s","jwks_uri":"%s/keys","id_token_signing_alg_values_supported":["RS256"]}
                """.formatted(issuer, issuer));
        json("/keys", () -> new JWKSet(key.toPublicJWK()).toString());
        provider.start();
        properties.add("platform.security.issuer-uri", () -> issuer);
        properties.add("spring.datasource.url", DB::getJdbcUrl);
        properties.add("spring.datasource.username", () -> "platform_runtime");
        properties.add("spring.datasource.password", () -> "runtime-test-password");
        properties.add("spring.flyway.user", () -> "platform_migrator");
        properties.add("spring.flyway.password", () -> "migrator-test-password");
        properties.add("spring.flyway.create-schemas", () -> "false");
        properties.add("spring.flyway.schemas", () -> "public");
        properties.add("platform.idp-sync.enabled", () -> "true");
        properties.add("platform.idp-sync.connector-name", () -> "fixture-idp");
        properties.add("platform.idp-sync.active-key-id", () -> IDP_KEY);
        properties.add("platform.idp-sync.active-secret", () -> IDP_SECRET);
        properties.add("platform.idp-sync.previous-key-id", () -> IDP_PREVIOUS_KEY);
        properties.add("platform.idp-sync.previous-secret", () -> IDP_PREVIOUS_SECRET);
        properties.add("platform.idp-sync.maximum-event-age", () -> "PT24H");
    }

    private static void json(String path, java.util.function.Supplier<String> body) {
        provider.createContext(path, exchange -> {
            try (exchange) {
                byte[] data = body.get().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, data.length);
                exchange.getResponseBody().write(data);
            }
        });
    }

    @AfterAll
    static void stopProvider() {
        if (provider != null) provider.stop(0);
    }

    @LocalServerPort int port;
    @Autowired ObjectMapper mapper;

    private JWTClaimsSet.Builder claims(String subject, String scopes) {
        return new JWTClaimsSet.Builder().issuer(issuer).subject(subject).audience(List.of("other", "platform-test"))
                .expirationTime(Date.from(Instant.now().plusSeconds(300)))
                .issueTime(Date.from(Instant.now()))
                .claim("tenant_id", "local-development-tenant").claim("app_id", "product-a").claim("scope", scopes);
    }

    private String token(JWTClaimsSet.Builder claims) throws Exception {
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims.build());
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }

    private String call(int expected, String path, String bearer, String body) throws Exception {
        return call(expected, body == null ? "GET" : "POST", path, bearer, body);
    }

    private String call(int expected, String method, String path, String bearer, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10));
        if (bearer != null) request.header("Authorization", "Bearer " + bearer);
        if (body != null) request.header("Content-Type", "application/json")
                .header("Idempotency-Key", UUID.randomUUID().toString());
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body));
        var response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(expected, response.statusCode(), path);
        return response.body();
    }

    private tools.jackson.databind.JsonNode updateAccess(String operator, String subject,
                                                          boolean blocked) throws Exception {
        return updateAccess("product-a", operator, subject, blocked);
    }

    private tools.jackson.databind.JsonNode updateAccess(String applicationId, String operator,
                                                          String subject, boolean blocked) throws Exception {
        String body = mapper.createObjectNode().put("blocked", blocked)
                .put("reason", blocked ? "security incident" : "restored after review").toString();
        return mapper.readTree(call(200, "PUT",
                "/api/v1/apps/" + applicationId + "/admin/access/subjects/" + subject, operator, body));
    }

    private String operatorWithAccess() throws Exception {
        return token(claims("access-operator", String.join(" ",
                "platform.access.manage", "runs.read", "runs.read.all",
                "workflows.manage", "workflows.read", "workflows.read.all", "workflows.cancel.all",
                "tools.manage", "tools.read", "tools.review", "platform.catalog.manage")));
    }

    private HttpResponse<String> signedWebhook(String keyId, String secret, String eventId,
                                                Instant timestamp, String body) throws Exception {
        byte[] payload = body.getBytes(StandardCharsets.UTF_8);
        String unix = Long.toString(timestamp.getEpochSecond());
        String canonical = unix + "\n" + eventId + "\n"
                + HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(payload));
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String signature = "v1=" + HexFormat.of().formatHex(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + IDP_PATH))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .header("X-IdP-Key-Id", keyId)
                .header("X-IdP-Timestamp", unix)
                .header("X-IdP-Event-Id", eventId)
                .header("X-IdP-Signature", signature)
                .POST(HttpRequest.BodyPublishers.ofByteArray(payload)).build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private String webhookBody(String eventId, String action, String subject, Instant occurredAt,
                               long sequence, String reason) {
        return mapper.createObjectNode()
                .put("eventId", eventId).put("action", action)
                .put("tenantId", "local-development-tenant").put("applicationId", "product-a")
                .put("subjectId", subject).put("occurredAt", occurredAt.toString())
                .put("sequence", sequence).put("reason", reason).toString();
    }

    private int webhookCount(String column, String value) throws Exception {
        try (var db = DriverManager.getConnection(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword());
             var query = db.prepareStatement(
                     "select count(*) from platform_subject_access_decisions where " + column + " = ?")) {
            query.setString(1, value);
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                return rows.getInt(1);
            }
        }
    }

    private long count(String table, String column, Object value) throws Exception {
        try (var db = DriverManager.getConnection(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword());
             var query = db.prepareStatement("select count(*) from " + table + " where " + column + " = ?")) {
            query.setObject(1, value);
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                return rows.getLong(1);
            }
        }
    }

    private void assertAttempt(UUID runId, String status, String errorCode) throws Exception {
        try (var db = DriverManager.getConnection(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword());
             var query = db.prepareStatement("select status, error_code from ai_run_attempts where run_id = ?")) {
            query.setObject(1, runId);
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                assertEquals(status, rows.getString(1));
                if (errorCode == null) {
                    assertNull(rows.getString(2));
                } else {
                    assertEquals(errorCode, rows.getString(2));
                }
                assertFalse(rows.next());
            }
        }
    }

    private void assertNoReservedBudget() throws Exception {
        try (var db = DriverManager.getConnection(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword());
             var sql = db.createStatement();
             var rows = sql.executeQuery("""
                     select (select reserved_budget from platform_tenants
                              where tenant_id = 'local-development-tenant')
                          + (select reserved_budget from platform_applications
                              where tenant_id = 'local-development-tenant' and application_id = 'product-a')
                          + (select coalesce(sum(reserved_budget), 0) from application_capability_bindings
                              where tenant_id = 'local-development-tenant' and application_id = 'product-a')
                     """)) {
            assertTrue(rows.next());
            assertEquals(0L, rows.getLong(1));
        }
    }

    @Test
    void refreshesSigningKeysOnRotationAndRejectsRetiredKeyAfterRefresh() throws Exception {
        var original = token(claims("reader", "knowledge.read"));
        call(200, SPACES, original, null);
        key = new RSAKeyGenerator(2048).keyID("rotated").generate();
        call(200, SPACES, token(claims("reader", "knowledge.read")), null);
        call(401, SPACES, original, null);
    }

    @Autowired io.github.hh112ux.platform.runtime.RunRepository runs;
    @Autowired io.github.hh112ux.platform.runtime.RunService runService;
    @Autowired io.github.hh112ux.platform.workflow.WorkflowRepository workflowRepository;
    @Autowired io.github.hh112ux.platform.workflow.WorkflowService workflowService;
    @Autowired io.github.hh112ux.platform.evaluation.EvaluationRepository evaluationRepository;
    @Autowired io.github.hh112ux.platform.evaluation.EvaluationService evaluationService;

    @Test
    void healthProbesArePublicAndMetricsRequireDedicatedScope() throws Exception {
        assertEquals("UP", mapper.readTree(call(200, "/actuator/health/liveness", null, null)).path("status").asString());
        assertEquals("UP", mapper.readTree(call(200, "/actuator/health/readiness", null, null)).path("status").asString());
        call(401, "/actuator/prometheus", null, null);
        call(403, "/actuator/prometheus", token(claims("reader", "knowledge.read")), null);
        var metrics = call(200, "/actuator/prometheus", token(claims("monitor", "platform.metrics.read")), null);
        assertTrue(metrics.contains("knowledge_parser_available"));
    }

    @Test
    void expiredBearerClosesTheStreamButDoesNotCancelTheDurableRun() throws Exception {
        String auth = token(claims("subscriber", "runs.create runs.read"));
        var receipt = mapper.readTree(call(202, APP + "capabilities/text-generation/versions/1/runs", auth,
                "{\"input\":{\"text\":\"subscription\"},\"mode\":\"async\"}"));
        String path = APP + "runs/" + receipt.path("runId").asString();
        String brief = token(claims("subscriber", "runs.read").expirationTime(Date.from(Instant.now().plusSeconds(3))));
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path + "/events"))
                .header("Authorization", "Bearer " + brief).timeout(Duration.ofSeconds(10)).build();
        try {
            var response = HTTP.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                    .get(8, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(200, response.statusCode());
            assertTrue(response.body().contains("queued"));
            assertFalse(response.body().contains("snapshot"));
            call(401, path, brief, null);
            assertEquals("QUEUED", mapper.readTree(call(200, path, auth, null)).path("status").asString());
        } finally {
            var cancel = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                    .header("Authorization", "Bearer " + auth).DELETE().build();
            assertEquals(200, HTTP.send(cancel, HttpResponse.BodyHandlers.discarding()).statusCode());
        }
    }

    @Test
    void disablingAnApplicationClosesItsStreamAndBlocksQueuedModelSubmission() throws Exception {
        String auth = token(claims("owner", "runs.create runs.read"));
        var receipt = mapper.readTree(call(202, APP + "capabilities/text-generation/versions/1/runs", auth,
                "{\"input\":{\"text\":\"fixture\"},\"mode\":\"async\"}"));
        var id = UUID.fromString(receipt.path("runId").asString());
        String path = APP + "runs/" + id;
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path + "/events"))
                .header("Authorization", "Bearer " + auth).timeout(Duration.ofSeconds(10)).build();
        var response = HTTP.send(request, HttpResponse.BodyHandlers.ofInputStream());
        assertEquals(200, response.statusCode());
        try (var stream = response.body();
             var db = DriverManager.getConnection(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword());
             var sql = db.createStatement()) {
            assertNotEquals(-1, stream.read());
            var work = runs.claim("access-check").orElseThrow();
            assertEquals(id, work.runId());
            String change = "update platform_applications set active=%s where tenant_id='local-development-tenant' and application_id='product-a'";
            try {
                assertEquals(1, sql.executeUpdate(change.formatted("false")));
                var closed = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                    try {
                        return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
                    } catch (java.io.IOException failure) {
                        throw new java.io.UncheckedIOException(failure);
                    }
                });
                assertFalse(closed.get(5, java.util.concurrent.TimeUnit.SECONDS).contains("snapshot"));
                assertTrue(runService.execute(work, "access-check"));
                call(403, path, auth, null);
            } finally {
                sql.executeUpdate(change.formatted("true"));
            }
            var result = mapper.readTree(call(200, path, auth, null));
            assertEquals("APPLICATION_INACTIVE", result.path("errorCode").asString());
            assertEquals("FAILED", result.path("status").asString());
            try (var rows = sql.executeQuery("select status from ai_run_attempts where run_id='" + id + "'")) {
                assertTrue(rows.next());
                assertEquals("INTERRUPTED", rows.getString(1));
                assertFalse(rows.next());
            }
            try (var rows = sql.executeQuery("select reserved_budget from platform_applications where application_id='product-a' and tenant_id='local-development-tenant'")) {
                assertTrue(rows.next());
                assertEquals(0, rows.getLong(1));
            }
        }
    }

    @Test
    void aclPreflightAllowsPutFromTheConfiguredFrontendOnly() throws Exception {
        for (String origin : List.of("http://localhost:5173", "https://unregistered.example")) {
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + APP
                    + "admin/knowledge/docs/documents/" + UUID.randomUUID() + "/acl"))
                    .header("Origin", origin).header("Access-Control-Request-Method", "PUT")
                    .header("Access-Control-Request-Headers", "authorization,content-type")
                    .method("OPTIONS", HttpRequest.BodyPublishers.noBody()).build();
            var response = HTTP.send(request, HttpResponse.BodyHandlers.discarding());
            if (origin.equals("http://localhost:5173")) {
                assertEquals(200, response.statusCode());
                assertEquals(origin, response.headers().firstValue("Access-Control-Allow-Origin").orElseThrow());
                assertTrue(response.headers().firstValue("Access-Control-Allow-Methods").orElseThrow().contains("PUT"));
            } else {
                assertEquals(403, response.statusCode());
            }
        }
    }

    @Test
    void validatesDelegationBeforeAccessingTheApplication() throws Exception {
        call(401, SPACES, null, null);
        var reader = claims("reader", "knowledge.read");
        call(200, SPACES, token(reader), null);
        call(403, SPACES.replace("product-a", "product-b"), token(reader), null);
        call(403, SPACES, token(claims("reader", "runs.read")), null);
        call(403, SPACES, token(claims("reader", "knowledge.read").claim("tenant_id", "unregistered")), null);
        for (var invalid : List.of(claims("user", "knowledge.read").issuer(issuer + "/wrong"),
                claims("user", "knowledge.read").audience("different-service"),
                claims("user", "knowledge.read").expirationTime(null),
                claims("user", "knowledge.read").issueTime(null),
                claims("user", "knowledge.read").issueTime(Date.from(Instant.now().plusSeconds(90))),
                claims("user", "knowledge.read")
                        .expirationTime(Date.from(Instant.now().plusSeconds(5)))
                        .issueTime(Date.from(Instant.now().plusSeconds(10))),
                claims("user", "knowledge.read").expirationTime(Date.from(Instant.now().minusSeconds(300))),
                claims("user", "knowledge.read").claim("app_id", "*"),
                claims("user", "knowledge.read").claim("tenant_id", null),
                claims("user", "knowledge.read").claim("platform_scopes", List.of(123)),
                claims(" ", "knowledge.read"))) {
            call(401, SPACES, token(invalid), null);
        }
    }

    @Test
    void sameSubjectAndApplicationRemainIsolatedAcrossTenantsAndDisabledAccounts() throws Exception {
        String tenant = "second-tenant";
        String second = token(claims("owner", "knowledge.read").claim("tenant_id", tenant));
        try (var db = DriverManager.getConnection(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword());
             var sql = db.createStatement()) {
            sql.execute("insert into platform_tenants(tenant_id,display_name) values ('second-tenant','Second')");
            sql.execute("insert into platform_applications(tenant_id,application_id,display_name) values ('second-tenant','product-a','A')");
            call(201, APP + "admin/knowledge/spaces", token(claims("owner", "knowledge.manage")),
                    "{\"spaceKey\":\"first-only\"}");
            assertEquals("[]", call(200, SPACES, second, null));
            sql.execute("update platform_applications set active=false where tenant_id='second-tenant'");
            call(403, SPACES, second, null);
            sql.execute("update platform_applications set active=true where tenant_id='second-tenant'");
            sql.execute("update platform_tenants set active=false where tenant_id='second-tenant'");
            call(403, SPACES, second, null);
        }
    }

    @Test
    void managementDoesNotGrantReadAccessToRestrictedDocuments() throws Exception {
        var owner = token(claims("owner", "knowledge.read").claim("platform_scopes", List.of("knowledge.manage")));
        var other = token(claims("other", "knowledge.manage knowledge.read"));
        call(201, APP + "admin/knowledge/spaces", owner, "{\"spaceKey\":\"private-docs\"}");
        call(200, APP + "admin/knowledge/private-docs/documents?restricted=true", owner,
                "{\"sourceKey\":\"policy\",\"title\":\"Terms\",\"content\":\"refund policy\"}");
        String path = APP + "knowledge/private-docs/search";
        String query = "{\"query\":\"refund\"}";
        assertEquals(1, mapper.readTree(call(200, path, owner, query)).size());
        assertEquals("[]", call(200, path, other, query));
    }

    @Test
    void proposalReviewRequiresBothReadAndReviewScopes() throws Exception {
        var author = token(claims("author", "tools.manage tools.read tools.propose"));
        var reviewer = token(claims("reviewer", "tools.read").claim("platform_scopes", "tools.review"));
        String schema = mapper.createObjectNode().put("$schema", "https://json-schema.org/draft/2020-12/schema")
                .put("type", "object").toString();
        var tool = mapper.createObjectNode().put("toolKey", "jwt-review").put("name", "Review")
                .put("effect", "PROPOSAL").put("endpoint", "stub://echo")
                .put("inputSchema", schema).put("outputSchema", schema);
        call(201, APP + "admin/tools", author, tool.toString());
        var proposal = mapper.readTree(call(201, APP + "tools/jwt-review/versions/1/proposals", author,
                "{\"target\":\"ticket\",\"input\":{}}"));
        String path = APP + "tools/proposals/" + proposal.path("proposalId").asString();
        var detail = mapper.readTree(call(200, path, reviewer, null));
        String decision = mapper.createObjectNode().put("requestHash", detail.path("requestHash").asString())
                .put("decision", "APPROVED").toString();
        call(403, path + "/decisions", author, decision);
        call(403, path + "/decisions", token(claims("reviewer", "tools.review")), decision);
        var receipt = mapper.readTree(call(200, path + "/decisions", reviewer, decision));
        assertEquals("reviewer", receipt.path("decidedBy").asString());
    }

    @Test
    void personalRevocationBlocksApiClosesStreamsAndRestorationRequiresFreshToken() throws Exception {
        String subject = "revoked-streamer";
        String oldToken = token(claims(subject, "runs.create runs.read"));
        String operator = operatorWithAccess();
        var receipt = mapper.readTree(call(202, APP + "capabilities/text-generation/versions/1/runs", oldToken,
                "{\"input\":{\"text\":\"stream revocation\"},\"mode\":\"async\"}"));
        UUID runId = UUID.fromString(receipt.path("runId").asString());
        String runPath = APP + "runs/" + runId;
        var streamRequest = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + runPath + "/events"))
                .header("Authorization", "Bearer " + oldToken).timeout(Duration.ofSeconds(10)).build();
        var streamResponse = HTTP.send(streamRequest, HttpResponse.BodyHandlers.ofInputStream());
        assertEquals(200, streamResponse.statusCode());
        try (var stream = streamResponse.body();
             var db = DriverManager.getConnection(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword());
             var sql = db.createStatement()) {
            assertNotEquals(-1, stream.read());
            var forbidden = mapper.readTree(call(403, "GET",
                    APP + "admin/access/subjects/" + subject, oldToken, null));
            assertEquals("RESOURCE_FORBIDDEN", forbidden.path("code").asString());

            var revoked = updateAccess(operator, subject, true);
            assertTrue(revoked.path("blocked").asBoolean());
            assertEquals("API", revoked.path("source").asString());
            var blocked = mapper.readTree(call(403, runPath, oldToken, null));
            assertEquals("SUBJECT_ACCESS_REVOKED", blocked.path("code").asString());

            var closed = CompletableFuture.supplyAsync(() -> {
                try {
                    return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
                } catch (java.io.IOException failure) {
                    throw new java.io.UncheckedIOException(failure);
                }
            });
            assertFalse(closed.get(5, TimeUnit.SECONDS).contains("snapshot"));

            var restored = updateAccess(operator, subject, false);
            assertFalse(restored.path("blocked").asBoolean());
            var stale = mapper.readTree(call(403, runPath, oldToken, null));
            assertEquals("SUBJECT_ACCESS_STALE", stale.path("code").asString());

            try (var actions = sql.executeQuery("""
                    select action from platform_audit_events
                     where resource_type = 'SUBJECT_ACCESS' and resource_id = 'revoked-streamer'
                     order by audit_id
                    """)) {
                assertTrue(actions.next());
                assertEquals("SUBJECT_ACCESS_REVOKED", actions.getString(1));
                assertTrue(actions.next());
                assertEquals("SUBJECT_ACCESS_RESTORED", actions.getString(1));
                assertFalse(actions.next());
            }
        }

        Thread.sleep(1100);
        String fresh = token(claims(subject, "runs.create runs.read"));
        assertEquals("QUEUED", mapper.readTree(call(200, runPath, fresh, null)).path("status").asString());
        var cancelled = mapper.readTree(call(200, "DELETE", runPath, fresh, null));
        assertEquals("CANCELLED", cancelled.path("run").path("status").asString());
        var oldStillStale = mapper.readTree(call(403, runPath, oldToken, null));
        assertEquals("SUBJECT_ACCESS_STALE", oldStillStale.path("code").asString());
    }

    @Test
    void personalRevocationStopsQueuedWorkAndRestorationKeepsPreRestoreWorkStale() throws Exception {
        String subject = "revoked-runner";
        String oldToken = token(claims(subject, "runs.create runs.read"));
        String operator = operatorWithAccess();
        String body = "{\"input\":{\"text\":\"queued before revocation\"},\"mode\":\"async\"}";
        String firstRun = mapper.readTree(call(202,
                APP + "capabilities/text-generation/versions/1/runs", oldToken, body)).path("runId").asString();
        String secondRun = mapper.readTree(call(202,
                APP + "capabilities/text-generation/versions/1/runs", oldToken, body)).path("runId").asString();
        UUID firstId = UUID.fromString(firstRun);
        UUID secondId = UUID.fromString(secondRun);

        var firstWork = runs.claim("revocation-worker-1").orElseThrow();
        assertEquals(firstId, firstWork.runId());
        updateAccess(operator, subject, true);
        assertTrue(runService.execute(firstWork, "revocation-worker-1"));
        var firstFailed = mapper.readTree(call(200, APP + "runs/" + firstRun, operator, null));
        assertEquals("FAILED", firstFailed.path("status").asString());
        assertEquals("SUBJECT_ACCESS_REVOKED", firstFailed.path("errorCode").asString());
        assertAttempt(firstId, "INTERRUPTED", "SUBJECT_ACCESS_REVOKED");

        updateAccess(operator, subject, false);
        var staleCredential = mapper.readTree(call(403, APP + "runs/" + firstRun, oldToken, null));
        assertEquals("SUBJECT_ACCESS_STALE", staleCredential.path("code").asString());
        var secondWork = runs.claim("revocation-worker-2").orElseThrow();
        assertEquals(secondId, secondWork.runId());
        assertTrue(runService.execute(secondWork, "revocation-worker-2"));
        var secondFailed = mapper.readTree(call(200, APP + "runs/" + secondRun, operator, null));
        assertEquals("FAILED", secondFailed.path("status").asString());
        assertEquals("SUBJECT_ACCESS_STALE", secondFailed.path("errorCode").asString());
        assertAttempt(secondId, "INTERRUPTED", "SUBJECT_ACCESS_STALE");

        Thread.sleep(1100);
        String fresh = token(claims(subject, "runs.create runs.read"));
        String thirdRun = mapper.readTree(call(202,
                APP + "capabilities/text-generation/versions/1/runs", fresh, body)).path("runId").asString();
        UUID thirdId = UUID.fromString(thirdRun);
        var thirdWork = runs.claim("revocation-worker-3").orElseThrow();
        assertEquals(thirdId, thirdWork.runId());
        assertTrue(runService.execute(thirdWork, "revocation-worker-3"));
        var thirdCompleted = mapper.readTree(call(200, APP + "runs/" + thirdRun, fresh, null));
        assertEquals("SUCCEEDED", thirdCompleted.path("status").asString());
        assertAttempt(thirdId, "SUCCEEDED", null);
        assertNoReservedBudget();
    }

    @Test
    void signedWebhookEventsAreIdempotentOrderedAndAudited() throws Exception {
        String subject = "webhook-sync-" + UUID.randomUUID();
        Instant now = Instant.now();
        String eventId = "evt-" + UUID.randomUUID();
        String revoke = webhookBody(eventId, "REVOKE", subject, now.minusSeconds(3), 10, "idp revoke");
        var first = signedWebhook(IDP_KEY, IDP_SECRET, eventId, now, revoke);
        assertEquals(200, first.statusCode(), first.body());
        var firstJson = mapper.readTree(first.body());
        assertFalse(firstJson.path("duplicate").asBoolean());
        assertTrue(firstJson.path("applied").asBoolean());
        assertFalse(firstJson.path("outOfOrder").asBoolean());
        assertTrue(firstJson.path("state").path("blocked").asBoolean());
        assertEquals("IDP", firstJson.path("state").path("source").asString());
        assertEquals("idp:fixture-idp", firstJson.path("state").path("changedBy").asString());

        var duplicate = signedWebhook(IDP_KEY, IDP_SECRET, eventId, now, revoke);
        assertEquals(200, duplicate.statusCode());
        assertTrue(mapper.readTree(duplicate.body()).path("duplicate").asBoolean());
        assertEquals(1, webhookCount("event_id", eventId));

        String conflicting = webhookBody(eventId, "RESTORE", subject, now.minusSeconds(3), 10, "changed");
        assertEquals(409, signedWebhook(IDP_KEY, IDP_SECRET, eventId, now, conflicting).statusCode());
        assertEquals(1, webhookCount("event_id", eventId));

        String oldId = "evt-old-" + UUID.randomUUID();
        String olderRestore = webhookBody(oldId, "RESTORE", subject, now.minusSeconds(20), 9, "delayed old");
        var oldResponse = signedWebhook(IDP_PREVIOUS_KEY, IDP_PREVIOUS_SECRET, oldId, now, olderRestore);
        assertEquals(200, oldResponse.statusCode(), oldResponse.body());
        var oldJson = mapper.readTree(oldResponse.body());
        assertTrue(oldJson.path("outOfOrder").asBoolean());
        assertFalse(oldJson.path("applied").asBoolean());
        assertTrue(oldJson.path("state").path("blocked").asBoolean());

        String restoreId = "evt-restore-" + UUID.randomUUID();
        String newerRestore = webhookBody(restoreId, "RESTORE", subject, now.minusSeconds(1), 11, "restored");
        var restored = signedWebhook(IDP_KEY, IDP_SECRET, restoreId, now, newerRestore);
        assertEquals(200, restored.statusCode(), restored.body());
        assertTrue(mapper.readTree(restored.body()).path("applied").asBoolean());
        assertFalse(mapper.readTree(restored.body()).path("state").path("blocked").asBoolean());
        assertEquals(3, webhookCount("subject_id", subject));

        try (var db = DriverManager.getConnection(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword());
             var query = db.prepareStatement("""
                     select action, detail->>'eventId', detail->>'sequence'
                       from platform_audit_events
                      where resource_type = 'SUBJECT_ACCESS' and resource_id = ? and detail->>'source' = 'IDP'
                      order by audit_id
                     """)) {
            query.setString(1, subject);
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                assertEquals("SUBJECT_ACCESS_REVOKED", rows.getString(1));
                assertEquals(eventId, rows.getString(2));
                assertEquals("10", rows.getString(3));
                assertTrue(rows.next());
                assertEquals("SUBJECT_ACCESS_RESTORED", rows.getString(1));
                assertEquals(oldId, rows.getString(2));
                assertTrue(rows.next());
                assertEquals("SUBJECT_ACCESS_RESTORED", rows.getString(1));
                assertEquals(restoreId, rows.getString(2));
                assertFalse(rows.next());
            }
        }
        String metrics = call(200, "/actuator/prometheus", token(claims("monitor-sync",
                "platform.metrics.read")), null);
        assertTrue(metrics.contains("platform_idp_revocation_events_total"));
    }

    @Test
    void webhookSignatureReplayAndStalenessFailClosed() throws Exception {
        String subject = "webhook-reject-" + UUID.randomUUID();
        Instant now = Instant.now();
        String eventId = "evt-reject-" + UUID.randomUUID();
        String body = webhookBody(eventId, "REVOKE", subject, now.minusSeconds(1), 1, "test");

        assertEquals(401, signedWebhook(IDP_KEY, "wrong-secret-that-is-still-long-enough-0000",
                eventId, now, body).statusCode());
        assertEquals(401, signedWebhook("unknown-key", IDP_SECRET, eventId, now, body).statusCode());
        assertEquals(401, signedWebhook(IDP_KEY, IDP_SECRET, eventId, now.minusSeconds(600), body).statusCode());
        String tooOldId = "evt-old-" + UUID.randomUUID();
        String tooOld = webhookBody(tooOldId, "REVOKE", subject,
                now.minus(Duration.ofHours(30)), 1, "old");
        var stale = signedWebhook(IDP_KEY, IDP_SECRET, tooOldId, now, tooOld);
        assertEquals(422, stale.statusCode());
        assertEquals("IDP_EVENT_TOO_OLD", mapper.readTree(stale.body()).path("code").asString());
        String unknownId = "evt-unknown-" + UUID.randomUUID();
        String unknown = webhookBody(unknownId, "REVOKE", subject,
                now.minusSeconds(1), 1, "test").replace("product-a", "unknown-app");
        var missing = signedWebhook(IDP_KEY, IDP_SECRET, unknownId, now, unknown);
        assertEquals(422, missing.statusCode());
        assertEquals(0, webhookCount("subject_id", subject));
    }

    @Test
    void signedWebhookRevocationBlocksApiClosesStreamsAndRestorationRequiresFreshToken() throws Exception {
        String subject = "webhook-streamer-" + UUID.randomUUID();
        String oldToken = token(claims(subject, "runs.create runs.read"));
        var receipt = mapper.readTree(call(202, APP + "capabilities/text-generation/versions/1/runs", oldToken,
                "{\"input\":{\"text\":\"webhook revocation\"},\"mode\":\"async\"}"));
        UUID runId = UUID.fromString(receipt.path("runId").asString());
        var secondReceipt = mapper.readTree(call(202, APP + "capabilities/text-generation/versions/1/runs",
                oldToken, "{\"input\":{\"text\":\"webhook stale work\"},\"mode\":\"async\"}"));
        UUID secondRunId = UUID.fromString(secondReceipt.path("runId").asString());
        String runPath = APP + "runs/" + runId;
        var streamRequest = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + runPath + "/events"))
                .header("Authorization", "Bearer " + oldToken).timeout(Duration.ofSeconds(10)).build();
        var streamResponse = HTTP.send(streamRequest, HttpResponse.BodyHandlers.ofInputStream());
        assertEquals(200, streamResponse.statusCode());
        Instant occurred = Instant.now();
        try (var stream = streamResponse.body()) {
            assertNotEquals(-1, stream.read());
            String revokeId = "evt-revoke-" + UUID.randomUUID();
            var revoked = signedWebhook(IDP_KEY, IDP_SECRET, revokeId, occurred,
                    webhookBody(revokeId, "REVOKE", subject, occurred.minusMillis(10), 1, "security"));
            assertEquals(200, revoked.statusCode(), revoked.body());
            var blocked = mapper.readTree(call(403, runPath, oldToken, null));
            assertEquals("SUBJECT_ACCESS_REVOKED", blocked.path("code").asString());
            var closed = CompletableFuture.supplyAsync(() -> {
                try {
                    return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
                } catch (java.io.IOException failure) {
                    throw new java.io.UncheckedIOException(failure);
                }
            });
            assertFalse(closed.get(5, TimeUnit.SECONDS).contains("snapshot"));
        }
        var firstWork = runs.claim("webhook-revocation-worker").orElseThrow();
        assertEquals(runId, firstWork.runId());
        assertTrue(runService.execute(firstWork, "webhook-revocation-worker"));
        assertAttempt(runId, "INTERRUPTED", "SUBJECT_ACCESS_REVOKED");
        String restoreId = "evt-restore-" + UUID.randomUUID();
        var restored = signedWebhook(IDP_KEY, IDP_SECRET, restoreId, Instant.now(),
                webhookBody(restoreId, "RESTORE", subject, Instant.now().minusMillis(5), 2, "reviewed"));
        assertEquals(200, restored.statusCode(), restored.body());
        var stale = mapper.readTree(call(403, runPath, oldToken, null));
        assertEquals("SUBJECT_ACCESS_STALE", stale.path("code").asString());
        var secondWork = runs.claim("webhook-revocation-worker-2").orElseThrow();
        assertEquals(secondRunId, secondWork.runId());
        assertTrue(runService.execute(secondWork, "webhook-revocation-worker-2"));
        assertAttempt(secondRunId, "INTERRUPTED", "SUBJECT_ACCESS_STALE");
        Thread.sleep(1100);
        String fresh = token(claims(subject, "runs.create runs.read"));
        assertEquals("FAILED", mapper.readTree(call(200, runPath, fresh, null)).path("status").asString());
        var newRun = mapper.readTree(call(202, APP + "capabilities/text-generation/versions/1/runs",
                fresh, "{\"input\":{\"text\":\"fresh after restore\"},\"mode\":\"async\"}"));
        assertNotNull(newRun.path("runId").asString());
        String freshRunId = newRun.path("runId").asString();
        assertEquals("CANCELLED", mapper.readTree(call(200, "DELETE",
                APP + "runs/" + freshRunId, fresh, null)).path("run").path("status").asString());
    }

    @Test
    void revokedApproverCannotDecideAndAnotherReviewerRemainsOperational() throws Exception {
        String operator = operatorWithAccess();
        String author = token(claims("revoked-approval-author", "tools.manage tools.read tools.propose"));
        String revokedReviewer = token(claims("revoked-reviewer",
                "tools.read").claim("platform_scopes", "tools.review"));
        String otherReviewer = token(claims("other-reviewer",
                "tools.read").claim("platform_scopes", "tools.review"));
        String toolKey = "jwt-revoke-" + UUID.randomUUID().toString().substring(0, 8);
        String schema = mapper.createObjectNode()
                .put("$schema", "https://json-schema.org/draft/2020-12/schema")
                .put("type", "object").toString();
        var tool = mapper.createObjectNode().put("toolKey", toolKey).put("name", "Review")
                .put("effect", "PROPOSAL").put("endpoint", "stub://echo")
                .put("inputSchema", schema).put("outputSchema", schema);
        call(201, APP + "admin/tools", author, tool.toString());
        var proposal = mapper.readTree(call(201,
                APP + "tools/" + toolKey + "/versions/1/proposals", author,
                "{\"target\":\"ticket\",\"input\":{}}"));
        String path = APP + "tools/proposals/" + proposal.path("proposalId").asString();
        var detail = mapper.readTree(call(200, path, revokedReviewer, null));
        String decision = mapper.createObjectNode().put("requestHash", detail.path("requestHash").asString())
                .put("decision", "APPROVED").toString();

        updateAccess(operator, "revoked-reviewer", true);
        var denied = mapper.readTree(call(403, path + "/decisions", revokedReviewer, decision));
        assertEquals("SUBJECT_ACCESS_REVOKED", denied.path("code").asString());
        var receipt = mapper.readTree(call(200, path + "/decisions", otherReviewer, decision));
        assertEquals("APPROVED", receipt.path("status").asString());
        assertEquals("other-reviewer", receipt.path("decidedBy").asString());
    }

    @Test
    void subjectAccessDecisionsRemainScopedToTenantAndApplication() throws Exception {
        String subject = "isolated-subject";
        String operatorA = operatorWithAccess();
        String operatorB = token(claims("access-operator-b", "platform.access.manage")
                .claim("app_id", "product-b"));
        String operatorSecondTenant = token(claims("access-operator-second", "platform.access.manage")
                .claim("tenant_id", "isolation-tenant"));
        try (var db = DriverManager.getConnection(DB.getJdbcUrl(), DB.getUsername(), DB.getPassword());
             var sql = db.createStatement()) {
            sql.execute("insert into platform_tenants(tenant_id, display_name) values ('isolation-tenant', 'Isolation') "
                    + "on conflict (tenant_id) do nothing");
            sql.execute("insert into platform_applications(tenant_id, application_id, display_name) "
                    + "values ('isolation-tenant', 'product-a', 'A') "
                    + "on conflict (tenant_id, application_id) do nothing");
            sql.execute("update platform_tenants set active = true where tenant_id = 'isolation-tenant'");
            sql.execute("update platform_applications set active = true where tenant_id = 'isolation-tenant'");
        }
        String pathB = "/api/v1/apps/product-b/admin/access/subjects/" + subject;
        String pathSecond = APP + "admin/access/subjects/" + subject;
        assertEquals("NONE", mapper.readTree(call(200, pathB, operatorB, null)).path("source").asString());
        assertEquals("NONE", mapper.readTree(call(200, pathSecond, operatorSecondTenant, null))
                .path("source").asString());

        assertTrue(updateAccess(operatorA, subject, true).path("blocked").asBoolean());
        assertTrue(mapper.readTree(call(200, APP + "admin/access/subjects/" + subject,
                operatorA, null)).path("blocked").asBoolean());
        assertFalse(mapper.readTree(call(200, pathB, operatorB, null)).path("blocked").asBoolean());
        assertFalse(mapper.readTree(call(200, pathSecond, operatorSecondTenant, null))
                .path("blocked").asBoolean());

        assertTrue(updateAccess("product-b", operatorB, subject, true).path("blocked").asBoolean());
        assertTrue(mapper.readTree(call(200, pathB, operatorB, null)).path("blocked").asBoolean());
        assertFalse(updateAccess("product-b", operatorB, subject, false).path("blocked").asBoolean());
        assertTrue(mapper.readTree(call(200, APP + "admin/access/subjects/" + subject,
                operatorA, null)).path("blocked").asBoolean());
        assertFalse(updateAccess(operatorA, subject, false).path("blocked").asBoolean());
    }

    @Test
    void workerRechecksPersonalAccessBeforeWorkflowAdmissionAndApprovalCreation() throws Exception {
        String operator = operatorWithAccess();
        String schema = """
                {"$schema":"https://json-schema.org/draft/2020-12/schema","type":"object",
                 "required":["text"],"properties":{"text":{"type":"string"}}}
                """;
        String workflowKey = "revoke-workflow-" + UUID.randomUUID().toString().substring(0, 8);
        String subject = "revoked-workflow";
        String subjectToken = token(claims(subject, "workflows.run workflows.read workflows.read.all "
                + "runs.read runs.read.all"));
        var step = generationStep();
        call(201, APP + "admin/workflows", operator,
                workflowBody(workflowKey, schema, step).toString());
        var runBody = mapper.createObjectNode();
        runBody.set("input", mapper.createObjectNode().put("text", "workflow revocation"));
        var started = mapper.readTree(call(202,
                APP + "workflows/" + workflowKey + "/versions/1/runs", subjectToken, runBody.toString()));
        UUID workflowRunId = UUID.fromString(started.path("workflowRunId").asString());
        var work = workflowRepository.claim("revocation-workflow-worker", 30).orElseThrow();
        assertEquals(workflowRunId, work.workflowRunId());
        updateAccess(operator, subject, true);
        workflowService.execute(work);
        var failed = mapper.readTree(call(200, APP + "workflows/runs/" + workflowRunId, operator, null));
        assertEquals("FAILED", failed.path("status").asString());
        assertEquals("SUBJECT_ACCESS_REVOKED", failed.path("errorCode").asString());
        assertEquals(0L, count("ai_runs", "idempotency_key", "workflow-" + workflowRunId + "-1"));

        String toolKey = "approval-" + UUID.randomUUID().toString().substring(0, 8);
        var tool = mapper.createObjectNode().put("toolKey", toolKey).put("name", "Approval")
                .put("effect", "PROPOSAL").put("endpoint", "stub://echo")
                .put("inputSchema", schema).put("outputSchema", schema);
        call(201, APP + "admin/tools", operator, tool.toString());
        var approvalStep = generationStep();
        var approval = mapper.createObjectNode().put("toolKey", toolKey).put("toolVersion", 1)
                .put("target", "ticket").put("ttlSeconds", 900);
        approvalStep.set("approval", approval);
        String approvalWorkflowKey = "revoke-approval-" + UUID.randomUUID().toString().substring(0, 8);
        String approvalSubject = "revoked-approval-workflow";
        String approvalToken = token(claims(approvalSubject,
                "workflows.run workflows.read runs.read tools.propose"));
        call(201, APP + "admin/workflows", operator,
                workflowBody(approvalWorkflowKey, schema, approvalStep).toString());
        var approvalStarted = mapper.readTree(call(202,
                APP + "workflows/" + approvalWorkflowKey + "/versions/1/runs", approvalToken, runBody.toString()));
        UUID approvalRunId = UUID.fromString(approvalStarted.path("workflowRunId").asString());
        var approvalWork = workflowRepository.claim("revocation-approval-worker", 30).orElseThrow();
        assertEquals(approvalRunId, approvalWork.workflowRunId());
        updateAccess(operator, approvalSubject, true);
        workflowService.execute(approvalWork);
        var approvalFailed = mapper.readTree(call(200,
                APP + "workflows/runs/" + approvalRunId, operator, null));
        assertEquals("FAILED", approvalFailed.path("status").asString());
        assertEquals("SUBJECT_ACCESS_REVOKED", approvalFailed.path("errorCode").asString());
        assertEquals(0L, count("platform_tool_proposals", "workflow_run_id", approvalRunId));
    }

    @Test
    void workerRechecksPersonalAccessBeforeEvaluationProviderCalls() throws Exception {
        String operator = operatorWithAccess();
        String subject = "revoked-evaluation";
        String subjectToken = token(claims(subject, "platform.catalog.manage"));
        String datasetKey = "revoke-evaluation-" + UUID.randomUUID().toString().substring(0, 8);
        var dataset = mapper.createObjectNode().put("datasetKey", datasetKey).put("description", "revocation");
        var evaluationCase = mapper.createObjectNode();
        evaluationCase.set("input", mapper.createObjectNode().put("text", "revocation"));
        evaluationCase.set("expectedOutput", mapper.createObjectNode()
                .put("text", "离线模型桩已收到请求：revocation"));
        evaluationCase.put("expectedOutcome", "COMPLETE").put("weight", 1);
        dataset.set("cases", mapper.createArrayNode().add(evaluationCase));
        call(201, APP + "admin/evaluations/datasets", subjectToken, dataset.toString());
        var runRequest = mapper.createObjectNode().put("datasetKey", datasetKey).put("datasetRevision", 1)
                .put("capabilityId", "text-generation").put("version", 1)
                .put("minimumScore", 0.8).put("timeoutSeconds", 60);
        var runResponse = mapper.readTree(call(202, APP + "admin/evaluations/runs",
                subjectToken, runRequest.toString()));
        UUID evaluationRunId = UUID.fromString(runResponse.path("evaluationRunId").asString());
        var work = evaluationRepository.claim("revocation-evaluation-worker", 30).orElseThrow();
        assertEquals(evaluationRunId, work.evaluationRunId());
        updateAccess(operator, subject, true);
        evaluationService.execute(work, "revocation-evaluation-worker");
        var failed = mapper.readTree(call(200,
                APP + "admin/evaluations/runs/" + evaluationRunId, operator, null));
        assertEquals("FAILED", failed.path("status").asString());
        assertEquals("SUBJECT_ACCESS_REVOKED", failed.path("errorCode").asString());
        assertEquals(0, failed.path("passedCases").asInt());
        assertEquals("[]", call(200,
                APP + "admin/evaluations/runs/" + evaluationRunId + "/results", operator, null));
    }

    private tools.jackson.databind.node.ObjectNode generationStep() {
        var step = mapper.createObjectNode();
        step.put("stepKey", "only").put("capabilityId", "text-generation").put("capabilityVersion", 1);
        var template = mapper.createObjectNode();
        template.putObject("text").put("$from", "input.text");
        step.set("inputTemplate", template);
        return step;
    }

    private tools.jackson.databind.node.ObjectNode workflowBody(String workflowKey, String schema,
                                                                tools.jackson.databind.JsonNode step) {
        var body = mapper.createObjectNode();
        body.put("workflowKey", workflowKey).put("name", "Revocation test").put("description", "")
                .put("inputSchema", schema).put("outputSchema", schema);
        body.set("steps", mapper.createArrayNode().add(step));
        return body;
    }
}
