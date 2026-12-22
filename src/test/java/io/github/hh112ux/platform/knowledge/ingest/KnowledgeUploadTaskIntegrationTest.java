package io.github.hh112ux.platform.knowledge.ingest;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.knowledge.KnowledgeService;
import io.github.hh112ux.platform.knowledge.KnowledgeSpaceRequest;
import io.github.hh112ux.platform.TestPostgresContainers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "platform.security.mode=development", "platform.model.mode=stub",
        "platform.runtime.worker-enabled=false",
        "platform.ingestion.enabled=true",
        "platform.ingestion.poll-interval=PT0.1S",
        "platform.ingestion.maximum-parallel-tasks=1"
})
class KnowledgeUploadTaskIntegrationTest {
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
    @Autowired KnowledgeFileService files;

    @Test
    void publishesOnceAndKeepsOriginalProviderIndependent() throws Exception {
        Caller caller = new Caller("local-development-tenant", "product-a", "upload-test-" + UUID.randomUUID(),
                Set.of("knowledge.manage", "knowledge.read"));
        String space = "upload-" + UUID.randomUUID().toString().substring(0, 8);
        knowledge.createSpace(caller, new KnowledgeSpaceRequest(space, "upload test"));
        byte[] content = "Refunds are available for fourteen days.".getBytes(StandardCharsets.UTF_8);
        var file = new MockMultipartFile("file", "policy.txt", "text/plain", content);
        String key = "key-" + UUID.randomUUID();

        var created = tasks.create(caller, space, "policy", "Policy", false, file, key);
        var duplicate = tasks.create(caller, space, "policy", "Policy", false, file, key);
        assertEquals(created.taskId(), duplicate.taskId());
        assertEquals("QUEUED", created.status());
        assertThrows(ApiException.class, () -> tasks.create(caller, space, "policy", "Policy", false,
                new MockMultipartFile("file", "other.txt", "text/plain", "different".getBytes()), key));

        var finished = await(caller, space, created.taskId());
        assertEquals("SUCCEEDED", finished.status());
        assertNotNull(finished.documentId());
        assertTrue(finished.completedAt() != null);
        var downloaded = files.download(caller, space, finished.documentId());
        assertArrayEquals(content, downloaded.bytes());
        assertEquals("policy.txt", downloaded.filename());
    }

    private KnowledgeUploadTaskService.UploadTaskView await(Caller caller, String space, UUID id)
            throws InterruptedException {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(20));
        KnowledgeUploadTaskService.UploadTaskView current;
        do {
            current = tasks.get(caller, space, id);
            if (Set.of("SUCCEEDED", "FAILED", "CANCELLED").contains(current.status())) {
                return current;
            }
            Thread.sleep(100);
        } while (Instant.now().isBefore(deadline));
        return current;
    }
}
