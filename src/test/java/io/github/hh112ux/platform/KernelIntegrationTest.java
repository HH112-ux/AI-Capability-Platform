package io.github.hh112ux.platform;

import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.catalog.BindingUpdate;
import io.github.hh112ux.platform.catalog.CapabilityService;
import io.github.hh112ux.platform.catalog.PublishRequest;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.kernel.CapabilityExecutor;
import io.github.hh112ux.platform.kernel.ExecutorRegistry;
import io.github.hh112ux.platform.runtime.JsonSchemaService;
import io.github.hh112ux.platform.runtime.RunRepository;
import io.github.hh112ux.platform.runtime.RunService;
import io.github.hh112ux.platform.runtime.RunRequest;
import io.github.hh112ux.platform.runtime.RunMode;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {"platform.security.mode=development", "platform.model.mode=stub",
        "platform.runtime.worker-enabled=false"})
class KernelIntegrationTest {
    private static final Caller ADMIN = new Caller("local-development-tenant", "product-b", "kernel-test",
            Set.of("platform.catalog.manage", "runs.read", "runs.create"));

    @Autowired CapabilityService catalog;
    @Autowired RunService service;
    @Autowired RunRepository runs;
    @Autowired ObjectMapper mapper;
    @Autowired List<CapabilityExecutor> executors;

    @Container
    static final PostgreSQLContainer POSTGRES = TestPostgresContainers.create("postgres:18.6")
            .withDatabaseName("ai_platform")
            .withUsername("ai_platform_owner")
            .withPassword("owner-test-password")
            .withInitScript("db/test-roles.sql");

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry properties) throws Exception {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), "platform_migrator", "migrator-test-password")
                .schemas("public").target("18").load().migrate();
        try (var db = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             var statement = db.createStatement();
             var fixture = KernelIntegrationTest.class.getResourceAsStream("/db/v18-kernel.sql")) {
            statement.execute(new String(fixture.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        }
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", () -> "platform_runtime");
        properties.add("spring.datasource.password", () -> "runtime-test-password");
        properties.add("spring.flyway.user", () -> "platform_migrator");
        properties.add("spring.flyway.password", () -> "migrator-test-password");
        properties.add("spring.flyway.create-schemas", () -> "false");
        properties.add("spring.flyway.schemas", () -> "public");
    }

    @Test
    void registryAndPublicationFailClosed() {
        var implementation = executors.getFirst();
        assertThrows(IllegalStateException.class, () -> new ExecutorRegistry(
                List.of(implementation, implementation), mapper, new JsonSchemaService()));
        int count = catalog.published(ADMIN).size();
        for (var executor : executors) {
            var c = executor.contract();
            var key = c.plan().executor();
            for (Map<String, Object> bad : List.<Map<String, Object>>of(
                    Map.of(), Map.of("executor", "unknown", "executorVersion", 1),
                    Map.of("executor", key, "executorVersion", 2),
                    Map.of("executor", key, "executorVersion", "1"),
                    Map.of("executor", key, "executorVersion", 1, "stream", true),
                    Map.of("executor", key, "executorVersion", 1, "contractVersion", 2),
                    Map.of("executor", key, "executorVersion", 1, "config", Map.of("ignored", 1)),
                    Map.of("executor", key, "executorVersion", 1, "effects", "write"),
                    Map.of("executor", key, "executorVersion", 1, "step", "other"),
                    Map.of("executor", key, "executorVersion", 1, "maximumAttempts", 2),
                    Map.of("executor", key, "executorVersion", 1, "steps", List.of()),
                    Map.of("executor", key, "executorVersion", 1, "resources", List.of("unknown")))) {
                assertEquals("INVALID_EXECUTION_PLAN", assertThrows(ApiException.class, () -> catalog.publish(ADMIN,
                        new PublishRequest(c.kind(), c.inputSchema(), c.outputSchema(), bad, ""))).code());
            }
            Map<String, Object> valid = Map.of("executor", key, "executorVersion", 1);
            assertEquals("INVALID_EXECUTION_PLAN", assertThrows(ApiException.class, () -> catalog.publish(ADMIN,
                    new PublishRequest("UNREGISTERED", c.inputSchema(), c.outputSchema(), valid, ""))).code());
            for (var request : List.of(new PublishRequest(c.kind(), "{}", c.outputSchema(), valid, ""),
                    new PublishRequest(c.kind(), c.inputSchema(), c.outputSchema().replace("object", "number"), valid, ""))) {
                assertEquals("INVALID_SCHEMA", assertThrows(ApiException.class, () -> catalog.publish(ADMIN, request)).code());
            }
        }
        assertEquals(count, catalog.published(ADMIN).size());
    }

    @Test
    void upgradeAndDispatchNewReleasesAlongsidePinnedRuns() {
        var historical = service.recent(ADMIN, 10).stream().filter(r -> r.output() != null).findFirst().orElseThrow();
        assertEquals(0, historical.release().contractVersion());
        assertTrue(historical.output().has("fields"));
        for (var executor : executors.stream().filter(CapabilityExecutor::supportsLegacy).toList()) {
            var c = executor.contract();
            var release = catalog.publish(ADMIN, new PublishRequest(c.kind(), c.inputSchema(), c.outputSchema(),
                    Map.of("executor", c.plan().executor(), "executorVersion", 1), "upgrade"));
            assertEquals(mapper.valueToTree(c.plan()), mapper.readTree(release.executionPlan()));
            assertEquals(2, release.version());
            catalog.activate(ADMIN, ADMIN.applicationId(), c.id(), release.version(),
                    new BindingUpdate("local-deterministic", "local-deterministic", "test", 2048, 50000000, 50000000, 45, 1));
        }
        var recovered = runs.claim("replacement").orElseThrow();
        assertEquals(2, recovered.leaseEpoch());
        assertEquals(0, recovered.release().contractVersion());
        assertTrue(service.execute(recovered, "replacement"));
        assertNull(service.get(ADMIN, recovered.runId()).errorCode());
        assertEquals(1, service.get(ADMIN, recovered.runId()).release().version());
        assertTrue(service.get(ADMIN, recovered.runId()).output().path("text").asString().contains("legacy"));
        assertEquals(historical.output(), service.get(ADMIN, historical.runId()).output());

        for (String id : List.of("text-generation", "structured-extraction")) {
            var input = mapper.createObjectNode().put("text", "订单金额 125 元");
            if (id.equals("structured-extraction")) {
                input.putArray("fields").addObject().put("name", "amount").put("description", "订单金额").put("type", "number");
            }
            var request = new RunRequest(input, Map.of(), RunMode.ASYNC);
            var queued = service.submit(ADMIN, id, 2, "v2", request).snapshot();
            var claimed = runs.claim("worker").orElseThrow();
            assertEquals(queued.runId(), claimed.runId());
            assertTrue(service.execute(claimed, "worker"));
            var replay = service.submit(ADMIN, id, 2, "v2", request).snapshot();
            assertEquals(queued.runId(), replay.runId());
            assertEquals("COMPLETE", replay.outcome());
            assertEquals(1, mapper.valueToTree(replay.usage()).path("providerAttempts").asInt());
            assertEquals(1, replay.release().contractVersion());
        }
    }
}
