package io.github.hh112ux.platform.knowledge.ingest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.time.OffsetDateTime;
import java.util.Set;
import java.util.UUID;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.access.TenantScope;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.knowledge.KnowledgeService;
import io.github.hh112ux.platform.knowledge.KnowledgeSpaceRequest;
import io.github.hh112ux.platform.TestPostgresContainers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "platform.security.mode=development", "platform.model.mode=stub",
        "platform.runtime.worker-enabled=false",
        "platform.ingestion.enabled=false"
})
class KnowledgeUploadTaskLifecycleIntegrationTest {
    @Container
    static final PostgreSQLContainer POSTGRES = TestPostgresContainers.create("postgres:18.6")
            .withDatabaseName("ai_platform").withUsername("ai_platform_owner")
            .withInitScript("db/test-roles.sql");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", () -> "platform_runtime");
        properties.add("spring.datasource.password", () -> "runtime-test-password");
        properties.add("spring.flyway.user", () -> "platform_migrator");
        properties.add("spring.flyway.password", () -> "migrator-test-password");
        properties.add("spring.flyway.create-schemas", () -> "false");
        properties.add("spring.flyway.schemas", () -> "public");
    }

    @Autowired KnowledgeUploadTaskService tasks;
    @Autowired KnowledgeService knowledge;
    @Autowired JdbcClient jdbc;
    @Autowired TransactionTemplate transactions;
    @Autowired TenantScope scope;

    @BeforeEach
    void clean() throws Exception {
        try (var owner = owner()) {
            owner.createStatement().execute("delete from knowledge_upload_tasks");
            owner.createStatement().execute("delete from platform_object_bytes");
            owner.createStatement().execute("delete from platform_objects");
        }
    }

    @Test
    void leaseRenewalTakeoverAndCancelRetryKeepSingleTerminalOwner() throws Exception {
        Caller caller = caller();
        String space = space(caller);
        var created = create(caller, space, "policy");
        UUID task = created.taskId();
        Claim first = claim("worker-a", 2).orElseThrow();
        assertEquals(1, first.attempt());
        assertEquals(1, first.epoch());

        assertFalse(renew(task, "worker-a", first.epoch() + 1, 30));
        assertTrue(renew(task, "worker-a", first.epoch(), 30));
        try (var owner = owner()) {
            owner.createStatement().executeUpdate("""
                    update knowledge_upload_tasks
                       set lease_expires_at = clock_timestamp() - interval '1 second'
                     where task_id = '%s'::uuid
                    """.formatted(task));
        }
        Claim second = claim("worker-b", 2).orElseThrow();
        assertEquals(task, second.id());
        assertEquals(2, second.attempt());
        assertEquals(2, second.epoch());
        assertFalse(renew(task, "worker-a", first.epoch(), 30));
        assertFalse(renew(task, "worker-b", second.epoch() + 1, 30));

        var cancelled = tasks.cancel(caller, space, task);
        assertEquals("CANCELLED", cancelled.status());
        Boolean staleRenewal = transactions.execute(status -> {
            scope.activate(caller);
            return jdbc.sql("select platform_renew_upload_task(:id, :worker, :epoch, 30)")
                    .param("id", task).param("worker", "worker-b").param("epoch", second.epoch())
                    .query(Boolean.class).single();
        });
        assertFalse(staleRenewal);

        var retried = tasks.retry(caller, space, task);
        assertEquals("QUEUED", retried.status());
        assertEquals(0, retried.attempts());
        assertTrue(claim("worker-c", 30).isPresent());
        assertTrue(claim("worker-d", 30).isEmpty());
        assertThrows(ApiException.class, () -> tasks.retry(caller, space, task));
    }

    @Test
    void exhaustedAttemptsCanBeManuallyRequeuedAndTenantQuotaIsEnforced() throws Exception {
        Caller caller = caller();
        String space = space(caller);
        UUID first = create(caller, space, "one").taskId();
        create(caller, space, "two");
        create(caller, space, "three");
        Claim claimed = claim("worker-a", 2).orElseThrow();
        assertEquals(first, claimed.id());
        assertEquals(1, claimed.attempt());
        Claim claimedSecond = claim("worker-b", 2).orElseThrow();
        assertTrue(claim("worker-c", 2).isEmpty(), "per-tenant concurrency limit must block a third claim");

        tasks.cancel(caller, space, claimedSecond.id());
        Claim third = claim("worker-c", 2).orElseThrow();
        assertEquals(1, third.attempt());

        try (var owner = owner()) {
            owner.createStatement().executeUpdate("""
                    update knowledge_upload_tasks
                       set status = 'FAILED', attempts = maximum_attempts, completed_at = clock_timestamp(),
                           lease_owner = NULL, lease_expires_at = NULL, retryable = false
                     where task_id = '%s'::uuid
                    """.formatted(third.id()));
        }
        var failed = tasks.get(caller, space, third.id());
        assertEquals("FAILED", failed.status());
        assertEquals(failed.maximumAttempts(), failed.attempts());
        var retried = tasks.retry(caller, space, third.id());
        assertEquals("QUEUED", retried.status());
        assertEquals(0, retried.attempts());
    }

    private Caller caller() {
        return new Caller("local-development-tenant", "product-a", "lifecycle-" + UUID.randomUUID(),
                Set.of("knowledge.manage", "knowledge.read"));
    }

    private String space(Caller caller) {
        String key = "lifecycle-" + UUID.randomUUID().toString().substring(0, 8);
        knowledge.createSpace(caller, new KnowledgeSpaceRequest(key, "lifecycle test"));
        return key;
    }

    private KnowledgeUploadTaskService.UploadTaskView create(Caller caller, String space, String source) {
        return tasks.create(caller, space, source, source, false, new MockMultipartFile("file",
                source + ".txt", "text/plain", ("content " + source).getBytes(StandardCharsets.UTF_8)),
                "key-" + UUID.randomUUID());
    }

    private java.util.Optional<Claim> claim(String worker, int maximumPerTenant) {
        return transactions.execute(status -> jdbc.sql("""
                        select * from platform_claim_upload_task(:worker, 30, :maximum)
                        """).param("worker", worker).param("maximum", maximumPerTenant)
                .query((row, index) -> new Claim(row.getObject("task_id", UUID.class),
                        row.getInt("task_attempt"), row.getLong("task_epoch"),
                        row.getObject("task_lease_expires_at", OffsetDateTime.class).toInstant())).optional());
    }

    private boolean renew(UUID task, String worker, long epoch, int seconds) {
        return Boolean.TRUE.equals(transactions.execute(status -> jdbc.sql("""
                        select platform_renew_upload_task(:id, :worker, :epoch, :seconds)
                        """).param("id", task).param("worker", worker).param("epoch", epoch)
                .param("seconds", seconds).query(Boolean.class).single()));
    }

    private static java.sql.Connection owner() throws Exception {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private record Claim(UUID id, int attempt, long epoch, java.time.Instant leaseExpiresAt) {}
}
