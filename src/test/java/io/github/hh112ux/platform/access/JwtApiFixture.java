package io.github.hh112ux.platform.access;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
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
import io.github.hh112ux.platform.TestPostgresContainers;
import org.junit.jupiter.api.AfterAll;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

abstract class JwtApiFixture {
    static final HttpClient HTTP = HttpClient.newHttpClient();
    private static HttpServer provider;
    static String issuer;
    static volatile RSAKey key;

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

    JWTClaimsSet.Builder claims(String subject, String scopes) {
        return new JWTClaimsSet.Builder().issuer(issuer).subject(subject).audience(List.of("other", "platform-test"))
                .expirationTime(Date.from(Instant.now().plusSeconds(300)))
                .issueTime(Date.from(Instant.now()))
                .claim("tenant_id", "local-development-tenant").claim("app_id", "product-a").claim("scope", scopes);
    }

    String token(JWTClaimsSet.Builder claims) throws Exception {
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims.build());
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }

    String call(int expected, String path, String bearer, String body) throws Exception {
        return call(expected, body == null ? "GET" : "POST", path, bearer, body);
    }

    String call(int expected, String method, String path, String bearer, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10));
        if (bearer != null) request.header("Authorization", "Bearer " + bearer);
        if (body != null) request.header("Content-Type", "application/json")
                .header("Idempotency-Key", UUID.randomUUID().toString());
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body));
        var response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(expected, response.statusCode(), () -> path + " " + mapper.readTree(response.body()).path("detail"));
        return response.body();
    }

}
