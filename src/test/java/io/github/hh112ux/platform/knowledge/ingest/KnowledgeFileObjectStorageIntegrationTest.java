package io.github.hh112ux.platform.knowledge.ingest;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.UUID;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.access.TenantScope;
import io.github.hh112ux.platform.knowledge.KnowledgeDocumentRequest;
import io.github.hh112ux.platform.knowledge.KnowledgeService;
import io.github.hh112ux.platform.knowledge.KnowledgeSpaceRequest;
import io.github.hh112ux.platform.storage.ObjectStorageService;
import io.github.hh112ux.platform.TestPostgresContainers;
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
class KnowledgeFileObjectStorageIntegrationTest {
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

    @Autowired KnowledgeFileService files;
    @Autowired KnowledgeService knowledge;
    @Autowired JdbcClient jdbc;
    @Autowired TransactionTemplate transactions;
    @Autowired TenantScope scope;

    @Test
    void syncUploadUsesGenericPostgresObjectPath() {
        Caller caller = caller();
        String space = space(caller);
        byte[] content = "Refunds are available for fourteen days.".getBytes(StandardCharsets.UTF_8);
        var document = files.upload(caller, space, "policy", "Policy",
                new MockMultipartFile("file", "policy.txt", "text/plain", content), false);

        UUID objectId = transactions.execute(status -> {
            scope.activate(caller);
            return jdbc.sql("""
                    select object_id from knowledge_document_object_links
                    where tenant_id = :tenant and application_id = :app
                      and document_id = :document and revision = :revision
                    """).param("tenant", caller.tenantId()).param("app", caller.applicationId())
                    .param("document", document.documentId()).param("revision", document.revision())
                    .query(UUID.class).single();
        });
        assertNotNull(objectId);
        String state = transactions.execute(status -> {
            scope.activate(caller);
            return jdbc.sql("""
                    select provider || '|' || status || '|' || object_bytes
                    from platform_objects where object_id = :id
                    """).param("id", objectId).query(String.class).single();
        });
        assertEquals("POSTGRES|COMMITTED|" + content.length, state);
        int legacyRows = transactions.execute(status -> {
            scope.activate(caller);
            return jdbc.sql("""
                    select count(*) from knowledge_file_objects
                    where document_id = :document and revision = :revision
                    """).param("document", document.documentId()).param("revision", document.revision())
                    .query(Integer.class).single();
        });
        assertEquals(0, legacyRows);
        var downloaded = files.download(caller, space, document.documentId());
        assertArrayEquals(content, downloaded.bytes());
        assertEquals("policy.txt", downloaded.filename());
    }

    @Test
    void downloadFallsBackToLegacyKnowledgeFileObject() {
        Caller caller = caller();
        String space = space(caller);
        byte[] content = "Legacy original bytes.".getBytes(StandardCharsets.UTF_8);
        String digest = ObjectStorageService.sha256(content);
        var document = knowledge.upsertDocument(caller, space,
                new KnowledgeDocumentRequest("legacy", "Legacy", "object:sha256:" + digest, "legacy text"));
        transactions.executeWithoutResult(status -> {
            scope.activate(caller);
            jdbc.sql("""
                    insert into knowledge_file_objects
                        (tenant_id, application_id, document_id, revision, filename, media_type,
                         object_sha256, object_bytes, created_by)
                    values (:tenant, :app, :document, :revision, 'legacy.txt', 'text/plain',
                            :digest, :bytes, :actor)
                    """).param("tenant", caller.tenantId()).param("app", caller.applicationId())
                    .param("document", document.documentId()).param("revision", document.revision())
                    .param("digest", digest).param("bytes", content).param("actor", caller.subject()).update();
        });
        var downloaded = files.download(caller, space, document.documentId());
        assertArrayEquals(content, downloaded.bytes());
        assertEquals("legacy.txt", downloaded.filename());
    }

    private Caller caller() {
        return new Caller("local-development-tenant", "product-a", "object-test-" + UUID.randomUUID(),
                Set.of("knowledge.manage", "knowledge.read"));
    }

    private String space(Caller caller) {
        String key = "objects-" + UUID.randomUUID().toString().substring(0, 8);
        knowledge.createSpace(caller, new KnowledgeSpaceRequest(key, "object storage test"));
        return key;
    }
}
