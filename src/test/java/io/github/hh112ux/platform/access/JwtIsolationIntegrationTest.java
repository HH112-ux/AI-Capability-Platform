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
import java.util.Date;
import java.util.List;
import java.util.UUID;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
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
    private static HttpServer provider;
    private static String issuer;
    private static volatile RSAKey key;

    @Container
    static final PostgreSQLContainer DB = new PostgreSQLContainer("postgres:18.6")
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
                .claim("tenant_id", "local-development-tenant").claim("app_id", "product-a").claim("scope", scopes);
    }

    private String token(JWTClaimsSet.Builder claims) throws Exception {
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims.build());
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }

    private String call(int expected, String path, String bearer, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10));
        if (bearer != null) request.header("Authorization", "Bearer " + bearer);
        if (body != null) request.header("Content-Type", "application/json")
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .POST(HttpRequest.BodyPublishers.ofString(body));
        var response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(expected, response.statusCode(), path);
        return response.body();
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
}
