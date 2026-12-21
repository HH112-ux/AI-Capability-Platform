package io.github.hh112ux.platform.knowledge.ingest;

import java.util.UUID;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.access.TenantScope;
import io.github.hh112ux.platform.common.ApiException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
class PostgresKnowledgeObjectStore implements KnowledgeObjectStore {
    private final JdbcClient jdbc;
    private final TenantScope tenantScope;

    PostgresKnowledgeObjectStore(JdbcClient jdbc, TenantScope tenantScope) {
        this.jdbc = jdbc;
        this.tenantScope = tenantScope;
    }

    @Override
    public void put(Caller caller, UUID documentId, int revision, File file) {
        tenantScope.activate(caller);
        int inserted = jdbc.sql("""
                insert into knowledge_file_objects
                    (tenant_id, application_id, document_id, revision, filename, media_type, object_sha256, object_bytes, created_by)
                values (:tenant, :app, :id, :revision, :filename, :type, :sha, :bytes, :actor)
                on conflict (document_id, revision) do nothing
                """)
                .param("tenant", caller.tenantId()).param("app", caller.applicationId())
                .param("id", documentId).param("revision", revision).param("filename", file.filename())
                .param("type", file.mediaType()).param("sha", file.sha256()).param("bytes", file.bytes())
                .param("actor", caller.subject()).update();
        if (inserted == 0) {
            String hash = jdbc.sql("""
                    select object_sha256 from knowledge_file_objects
                    where tenant_id = :tenant and application_id = :app and document_id = :id and revision = :revision
                    """)
                    .param("tenant", caller.tenantId()).param("app", caller.applicationId())
                    .param("id", documentId).param("revision", revision).query(String.class).single();
            if (!hash.equals(file.sha256())) {
                throw ApiException.conflict("KNOWLEDGE_FILE_CHANGED", "This revision already has another file.");
            }
        }
    }

    @Override
    public File get(Caller caller, UUID documentId, int revision) {
        tenantScope.activate(caller);
        return jdbc.sql("""
                select filename, media_type, object_sha256, object_bytes from knowledge_file_objects
                where tenant_id = :tenant and application_id = :app and document_id = :id and revision = :revision
                """)
                .param("tenant", caller.tenantId()).param("app", caller.applicationId())
                .param("id", documentId).param("revision", revision)
                .query((row, index) -> new File(row.getString("filename"), row.getString("media_type"),
                        row.getString("object_sha256"), row.getBytes("object_bytes")))
                .optional().orElseThrow(() -> ApiException.notFound("KNOWLEDGE_FILE_NOT_FOUND", "The file is unavailable."));
    }
}
