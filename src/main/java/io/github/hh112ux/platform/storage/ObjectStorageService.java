package io.github.hh112ux.platform.storage;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.access.TenantScope;
import io.github.hh112ux.platform.common.ApiException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class ObjectStorageService {
    private final JdbcClient jdbc;
    private final TenantScope scope;
    private final ObjectContentStore content;

    public ObjectStorageService(JdbcClient jdbc, TenantScope scope, ObjectContentStore content) {
        this.jdbc = jdbc;
        this.scope = scope;
        this.content = content;
    }

    @Transactional
    public StoredObject store(Caller caller, String filename, String mediaType, byte[] bytes) {
        caller.require("knowledge.manage");
        if (bytes.length == 0 || bytes.length > 10 * 1024 * 1024) {
            throw ApiException.badRequest("OBJECT_SIZE_INVALID", "The object size is outside the supported range.");
        }
        scope.activate(caller);
        UUID id = UUID.randomUUID();
        String key = content.key(caller.tenantId(), caller.applicationId(), id);
        String digest = sha256(bytes);
        jdbc.sql("""
                insert into platform_objects
                    (object_id, tenant_id, application_id, provider, storage_key, filename,
                     media_type, object_sha256, object_bytes, status, created_by)
                values (:id, :tenant, :app, :provider, :key, :filename, :type, :sha, :size, 'STAGED', :actor)
                """).param("id", id).param("tenant", caller.tenantId()).param("app", caller.applicationId())
                .param("provider", content.provider()).param("key", key).param("filename", filename)
                .param("type", mediaType).param("sha", digest).param("size", bytes.length)
                .param("actor", caller.subject()).update();
        content.put(key, mediaType, bytes);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status != STATUS_COMMITTED) {
                        try {
                            content.delete(key);
                        } catch (RuntimeException ignored) {
                        }
                    }
                }
            });
        }
        jdbc.sql("""
                update platform_objects set status = 'COMMITTED', committed_at = clock_timestamp()
                where object_id = :id and status = 'STAGED'
                """).param("id", id).update();
        return new StoredObject(id, filename, mediaType, digest, bytes.length);
    }

    @Transactional(readOnly = true)
    public StoredContent read(Caller caller, UUID objectId) {
        scope.activate(caller);
        Metadata metadata = jdbc.sql("""
                select filename, media_type, provider, storage_key, object_sha256, object_bytes
                from platform_objects where object_id = :id and status = 'COMMITTED'
                """).param("id", objectId).query((row, index) -> new Metadata(row.getString("filename"),
                        row.getString("media_type"), row.getString("provider"), row.getString("storage_key"),
                        row.getString("object_sha256"), row.getLong("object_bytes"))).optional()
                .orElseThrow(() -> ApiException.notFound("OBJECT_NOT_FOUND", "The object is unavailable."));
        if (!metadata.provider().equals(content.provider()) || metadata.size() > 10 * 1024 * 1024) {
            throw ApiException.unavailable("OBJECT_PROVIDER_UNAVAILABLE",
                    "The configured storage provider cannot read this object.");
        }
        byte[] bytes = content.get(metadata.key());
        if (bytes.length != metadata.size() || !sha256(bytes).equals(metadata.sha256())) {
            throw ApiException.unavailable("OBJECT_INTEGRITY", "The stored object could not be verified.");
        }
        return new StoredContent(new StoredObject(objectId, metadata.filename(), metadata.mediaType(),
                metadata.sha256(), metadata.size()), bytes);
    }

    public static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable.", exception);
        }
    }

    public record StoredObject(UUID objectId, String filename, String mediaType, String sha256, long bytes) {}
    public record StoredContent(StoredObject object, byte[] bytes) {}
    private record Metadata(String filename, String mediaType, String provider, String key, String sha256, long size) {}
}
