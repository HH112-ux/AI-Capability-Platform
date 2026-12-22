package io.github.hh112ux.platform.storage;

import java.util.Set;
import java.util.UUID;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "platform.storage.provider", havingValue = "postgres", matchIfMissing = true)
class PostgresObjectContentStore implements ObjectContentStore {
    private final JdbcClient jdbc;

    PostgresObjectContentStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public String provider() {
        return "POSTGRES";
    }

    @Override
    public Set<String> capabilities() {
        return Set.of("PUT", "GET", "DELETE");
    }

    @Override
    public String key(String tenant, String application, UUID objectId) {
        return objectId.toString();
    }

    @Override
    public void put(String key, String mediaType, byte[] content) {
        jdbc.sql("""
                insert into platform_object_bytes(object_id, tenant_id, application_id, object_bytes)
                select object_id, tenant_id, application_id, :bytes from platform_objects where object_id = :id
                on conflict (object_id) do update set object_bytes = excluded.object_bytes
                """).param("bytes", content).param("id", UUID.fromString(key)).update();
    }

    @Override
    public byte[] get(String key) {
        return jdbc.sql("select object_bytes from platform_object_bytes where object_id = :id")
                .param("id", UUID.fromString(key)).query(byte[].class).optional()
                .orElseThrow(() -> new IllegalStateException("Stored object content is unavailable."));
    }

    @Override
    public void delete(String key) {
        jdbc.sql("delete from platform_object_bytes where object_id = :id")
                .param("id", UUID.fromString(key)).update();
    }
}
