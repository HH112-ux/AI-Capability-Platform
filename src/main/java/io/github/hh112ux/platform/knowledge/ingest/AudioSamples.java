package io.github.hh112ux.platform.knowledge.ingest;

import java.time.Instant;
import java.util.UUID;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.access.TenantScope;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.knowledge.KnowledgeDocumentRequest;
import io.github.hh112ux.platform.knowledge.KnowledgeService;
import io.github.hh112ux.platform.storage.ObjectStorageService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class AudioSamples {
    private final JdbcClient jdbc;
    private final TenantScope scope;
    private final KnowledgeService knowledge;
    private final ObjectStorageService objects;

    AudioSamples(JdbcClient jdbc, TenantScope scope, KnowledgeService knowledge, ObjectStorageService objects) {
        this.jdbc = jdbc;
        this.scope = scope;
        this.knowledge = knowledge;
        this.objects = objects;
    }

    record AudioSample(UUID objectId, UUID documentId, String spaceKey, String sourceKey, int revision,
                       String filename, String mediaType, String sha256, long bytes, long durationMs,
                       Instant committedAt, String retention) {}

    @Transactional
    public AudioSample register(Caller caller, String space, String name, byte[] bytes) {
        scope.activate(caller);
        var object = objects.store(caller, name, PcmWave.MIME, bytes);
        var request = new KnowledgeDocumentRequest("wav-" + object.objectId(), name,
                "object:sha256:" + object.sha256(), "PCM WAV audio sample");
        var document = knowledge.upsertDocument(caller, space, request, true);
        jdbc.sql("""
                insert into knowledge_document_object_links
                    (tenant_id, application_id, document_id, revision, object_id)
                values (:tenant, :app, :document, :revision, :object)
                """).param("tenant", caller.tenantId()).param("app", caller.applicationId())
                .param("document", document.documentId()).param("revision", document.revision())
                .param("object", object.objectId()).update();
        jdbc.sql("""
                insert into platform_audit_events (tenant_id, application_id, actor, action, resource_type, resource_id, detail)
                values (:tenant, :app, :actor, 'AUDIO_REGISTERED', 'OBJECT', :id,
                        jsonb_build_object('documentId', :document, 'bytes', :size))
                """).param("tenant", caller.tenantId()).param("app", caller.applicationId())
                .param("actor", caller.subject()).param("id", object.objectId().toString())
                .param("document", document.documentId()).param("size", bytes.length).update();
        return visible(caller, object.objectId());
    }

    @Transactional
    public AudioSample visible(Caller caller, UUID id) {
        caller.require("knowledge.read");
        scope.activate(caller);
        // Check the locked row itself too, in case an ACL update commits during the lock wait.
        return jdbc.sql("""
                select d.document_id, s.space_key, d.source_key, d.current_revision,
                       o.filename, o.media_type, o.object_sha256, o.object_bytes, o.committed_at
                from platform_objects o join knowledge_document_object_links l on l.object_id = o.object_id
                join knowledge_documents d on d.document_id = l.document_id and d.current_revision = l.revision
                join knowledge_spaces s on s.space_id = d.space_id
                where o.object_id = :id and o.tenant_id = :tenant and o.application_id = :app
                  and d.tenant_id = o.tenant_id and d.application_id = o.application_id
                  and o.media_type = 'audio/wav' and o.status = 'COMMITTED'
                  and d.source_uri = 'object:sha256:' || o.object_sha256
                  and d.source_key = 'wav-' || o.object_id::text
                  and knowledge_can_read(d.document_id, :subject) and d.status = 'ACTIVE'
                  and (d.readers is null or :subject = any(d.readers))
                for share of d, o
                """).param("id", id).param("tenant", caller.tenantId()).param("app", caller.applicationId())
                .param("subject", caller.subject()).query((r, i) -> new AudioSample(id,
                        r.getObject("document_id", UUID.class), r.getString("space_key"), r.getString("source_key"),
                        r.getInt("current_revision"), r.getString("filename"), r.getString("media_type"),
                        r.getString("object_sha256"), r.getLong("object_bytes"),
                        (r.getLong("object_bytes") - PcmWave.HEADER) / PcmWave.BYTES_PER_MS,
                        r.getTimestamp("committed_at").toInstant(), "NO_AUTOMATIC_PURGE")).optional()
                .orElseThrow(() -> ApiException.notFound("KNOWLEDGE_FILE_NOT_FOUND", "Audio sample unavailable."));
    }

    @Transactional
    public ObjectStorageService.StoredContent read(Caller caller, UUID id) {
        visible(caller, id);
        return objects.read(caller, id);
    }
}
