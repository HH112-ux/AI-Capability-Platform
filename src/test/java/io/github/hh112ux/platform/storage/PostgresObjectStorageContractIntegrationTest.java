package io.github.hh112ux.platform.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import io.github.hh112ux.platform.access.TenantScope;
import io.github.hh112ux.platform.spi.AdapterContracts;
import io.github.hh112ux.platform.TestPostgresContainers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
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
class PostgresObjectStorageContractIntegrationTest {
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

    @Autowired ObjectContentStore content;
    @Autowired JdbcClient jdbc;
    @Autowired TransactionTemplate transactions;
    @Autowired TenantScope scope;

    @Test
    void postgresReferenceSatisfiesObjectStorageContract() {
        UUID objectId = UUID.randomUUID();
        String key = content.key("local-development-tenant", "product-a", objectId);
        ObjectContentStore scoped = new ObjectContentStore() {
            @Override public String provider() { return content.provider(); }
            @Override public Set<String> capabilities() { return content.capabilities(); }
            @Override public String key(String tenant, String application, UUID id) {
                return content.key(tenant, application, id);
            }
            @Override public void put(String objectKey, String mediaType, byte[] bytes) {
                transactions.executeWithoutResult(status -> {
                    scope.activate("local-development-tenant", "product-a");
                    content.put(objectKey, mediaType, bytes);
                });
            }
            @Override public byte[] get(String objectKey) {
                return transactions.execute(status -> {
                    scope.activate("local-development-tenant", "product-a");
                    return content.get(objectKey);
                });
            }
            @Override public void delete(String objectKey) {
                transactions.executeWithoutResult(status -> {
                    scope.activate("local-development-tenant", "product-a");
                    content.delete(objectKey);
                });
            }
            @Override public List<StoredKey> list(String prefix) { return content.list(prefix); }
        };
        AdapterContracts.objectStorage(scoped, key, () -> transactions.executeWithoutResult(status -> {
            scope.activate("local-development-tenant", "product-a");
            jdbc.sql("""
                    insert into platform_objects
                        (object_id, tenant_id, application_id, provider, storage_key, filename,
                         media_type, object_sha256, object_bytes, status, created_by, committed_at)
                    values (:id, 'local-development-tenant', 'product-a', 'POSTGRES', :key, 'a.bin',
                            'application/octet-stream', repeat('a', 64), 1, 'COMMITTED', 'contract', clock_timestamp())
                    """).param("id", objectId).param("key", key).update();
        }), false);
        assertEquals(1, scoped.apiVersion());
    }
}
