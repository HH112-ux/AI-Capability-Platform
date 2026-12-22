package io.github.hh112ux.platform.knowledge.ingest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.access.TenantScope;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.storage.ObjectStorageService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

@Service
public class KnowledgeUploadTaskService {
    private final JdbcClient jdbc;
    private final TenantScope scope;
    private final ObjectStorageService objects;
    private final TransactionTemplate transactions;

    public KnowledgeUploadTaskService(JdbcClient jdbc, TenantScope scope, ObjectStorageService objects,
                                      TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.scope = scope;
        this.objects = objects;
        this.transactions = transactions;
    }

    public UploadTaskView create(Caller caller, String spaceKey, String sourceKey, String title,
                                 boolean restricted, MultipartFile file, String idempotencyKey) {
        caller.require("knowledge.manage");
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 256) {
            throw ApiException.badRequest("UPLOAD_IDEMPOTENCY_KEY_REQUIRED",
                    "A non-empty Idempotency-Key of at most 256 characters is required.");
        }
        byte[] bytes = read(file);
        String filename = Optional.ofNullable(file.getOriginalFilename()).filter(name -> !name.isBlank())
                .orElse("upload.bin");
        String selectedTitle = title == null || title.isBlank() ? filename : title;
        String mediaType = Optional.ofNullable(file.getContentType()).filter(value -> !value.isBlank())
                .orElse("application/octet-stream");
        String requestHash = hash(String.join("\n", spaceKey, sourceKey, selectedTitle,
                Boolean.toString(restricted), ObjectStorageService.sha256(bytes)));
        Optional<UploadTaskView> existing = transactions.execute(status -> {
            scope.activate(caller);
            return findByIdempotency(caller, spaceKey, idempotencyKey);
        });
        if (existing.isPresent()) {
            return requireSame(existing.orElseThrow(), requestHash);
        }
        try {
            return transactions.execute(status -> {
                var stored = objects.store(caller, filename, mediaType, bytes);
                return insert(caller, spaceKey, sourceKey, selectedTitle,
                        restricted, idempotencyKey, requestHash, stored.objectId());
            });
        } catch (org.springframework.dao.DuplicateKeyException duplicate) {
            return requireSame(transactions.execute(status -> {
                scope.activate(caller);
                return findByIdempotency(caller, spaceKey, idempotencyKey).orElseThrow(() -> duplicate);
            }), requestHash);
        }
    }

    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public UploadTaskView get(Caller caller, String spaceKey, UUID taskId) {
        caller.require("knowledge.manage");
        scope.activate(caller);
        return jdbc.sql("""
                select t.* from knowledge_upload_tasks t join knowledge_spaces s on s.space_id = t.space_id
                where t.task_id = :id and s.space_key = :space
                """).param("id", taskId).param("space", spaceKey)
                .query((row, index) -> view(row)).optional()
                .orElseThrow(() -> ApiException.notFound("UPLOAD_TASK_NOT_FOUND", "The upload task is unavailable."));
    }

    public UploadTaskView cancel(Caller caller, String spaceKey, UUID taskId) {
        caller.require("knowledge.manage");
        return transactions.execute(status -> {
            scope.activate(caller);
            int updated = jdbc.sql("""
                    update knowledge_upload_tasks t
                    set status = 'CANCELLED', lease_owner = NULL, lease_expires_at = NULL,
                        completed_at = clock_timestamp(), updated_at = clock_timestamp()
                    from knowledge_spaces s
                    where t.space_id = s.space_id and t.task_id = :id and s.space_key = :space
                      and t.status IN ('QUEUED', 'RUNNING')
                    """).param("id", taskId).param("space", spaceKey).update();
            if (updated == 0) {
                UploadTaskView current = get(caller, spaceKey, taskId);
                if (!"CANCELLED".equals(current.status())) {
                    throw ApiException.conflict("UPLOAD_TASK_TERMINAL", "The upload task has already finished.");
                }
                return current;
            }
            return get(caller, spaceKey, taskId);
        });
    }

    public UploadTaskView retry(Caller caller, String spaceKey, UUID taskId) {
        caller.require("knowledge.manage");
        return transactions.execute(status -> {
            scope.activate(caller);
            int updated = jdbc.sql("""
                    update knowledge_upload_tasks t
                    set status = 'QUEUED', retryable = false, available_at = clock_timestamp(),
                        attempts = 0, error_code = NULL, document_id = NULL, document_revision = NULL,
                        lease_owner = NULL, lease_expires_at = NULL, completed_at = NULL,
                        updated_at = clock_timestamp()
                    from knowledge_spaces s
                    where t.space_id = s.space_id and t.task_id = :id and s.space_key = :space
                      and t.status IN ('FAILED', 'CANCELLED')
                    """).param("id", taskId).param("space", spaceKey).update();
            if (updated == 0) {
                get(caller, spaceKey, taskId);
                throw ApiException.conflict("UPLOAD_TASK_NOT_RETRYABLE",
                        "Only a failed or cancelled upload task can be retried.");
            }
            return get(caller, spaceKey, taskId);
        });
    }

    private UploadTaskView insert(Caller caller, String spaceKey, String sourceKey, String title,
                                  boolean restricted, String idempotencyKey, String requestHash, UUID objectId) {
        scope.activate(caller);
        UUID spaceId = jdbc.sql("""
                select space_id from knowledge_spaces where tenant_id = :tenant and application_id = :app
                  and space_key = :space
                """).param("tenant", caller.tenantId()).param("app", caller.applicationId())
                .param("space", spaceKey).query(UUID.class).optional()
                .orElseThrow(() -> ApiException.notFound("KNOWLEDGE_SPACE_NOT_FOUND", "The knowledge space is unavailable."));
        UUID id = jdbc.sql("""
                insert into knowledge_upload_tasks
                    (tenant_id, application_id, space_id, source_key, title, restricted, input_object_id,
                     idempotency_key, request_hash, created_by)
                values (:tenant, :app, :spaceId, :source, :title, :restricted, :object,
                        :idempotency, :hash, :creator)
                returning task_id
                """).param("tenant", caller.tenantId()).param("app", caller.applicationId())
                .param("spaceId", spaceId).param("source", sourceKey).param("title", title)
                .param("restricted", restricted).param("object", objectId).param("idempotency", idempotencyKey)
                .param("hash", requestHash).param("creator", caller.subject()).query(UUID.class).single();
        return get(caller, spaceKey, id);
    }

    private Optional<UploadTaskView> findByIdempotency(Caller caller, String spaceKey, String key) {
        return jdbc.sql("""
                select t.* from knowledge_upload_tasks t join knowledge_spaces s on s.space_id = t.space_id
                where t.tenant_id = :tenant and t.application_id = :app and t.created_by = :creator
                  and s.space_key = :space and t.idempotency_key = :key
                """).param("tenant", caller.tenantId()).param("app", caller.applicationId())
                .param("creator", caller.subject()).param("space", spaceKey).param("key", key)
                .query((row, index) -> view(row)).optional();
    }

    private static UploadTaskView requireSame(UploadTaskView view, String hash) {
        if (!view.requestHash().equals(hash)) {
            throw ApiException.conflict("UPLOAD_IDEMPOTENCY_CONFLICT",
                    "This idempotency key was used for different upload content.");
        }
        return view;
    }

    private static UploadTaskView view(java.sql.ResultSet row) throws java.sql.SQLException {
        return new UploadTaskView(row.getObject("task_id", UUID.class), row.getString("status"),
                row.getString("source_key"), row.getString("title"), row.getBoolean("restricted"),
                row.getObject("input_object_id", UUID.class), row.getInt("attempts"),
                row.getInt("maximum_attempts"), row.getBoolean("retryable"), row.getString("error_code"),
                row.getObject("document_id", UUID.class),
                row.getObject("document_revision", Integer.class),
                row.getObject("completed_at", OffsetDateTime.class), row.getString("request_hash"));
    }

    private static byte[] read(MultipartFile file) {
        try (var stream = file.getInputStream()) {
            byte[] bytes = stream.readNBytes(KnowledgeFileParser.MAX_FILE_BYTES + 1);
            if (bytes.length == 0) {
                throw ApiException.badRequest("UPLOAD_EMPTY", "An empty upload cannot be accepted.");
            }
            if (bytes.length > KnowledgeFileParser.MAX_FILE_BYTES) {
                throw KnowledgeFileParser.tooLarge();
            }
            return bytes;
        } catch (IOException exception) {
            throw ApiException.badRequest("UPLOAD_FAILED", "The uploaded file could not be read.");
        }
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable.", exception);
        }
    }

    public record UploadTaskView(UUID taskId, String status, String sourceKey, String title, boolean restricted,
                                 UUID inputObjectId, int attempts, int maximumAttempts, boolean retryable,
                                 String errorCode, UUID documentId, Integer documentRevision,
                                 OffsetDateTime completedAt,
                                 @com.fasterxml.jackson.annotation.JsonIgnore String requestHash) {}
}
