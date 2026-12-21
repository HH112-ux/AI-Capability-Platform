package io.github.hh112ux.platform.knowledge;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.access.TenantScope;
import io.github.hh112ux.platform.catalog.CapabilityRepository;
import io.github.hh112ux.platform.common.ApiException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Repository
public class KnowledgeRepository {

    private final JdbcClient jdbc;
    private final TenantScope tenantScope;
    private final TransactionTemplate transactions;

    public KnowledgeRepository(JdbcClient jdbc, TenantScope tenantScope, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.tenantScope = tenantScope;
        this.transactions = transactions;
    }

    public KnowledgeSpaceView createSpace(Caller caller, KnowledgeSpaceRequest request) {
        return transactions.execute(status -> {
            tenantScope.activate(caller);
            UUID spaceId = UUID.randomUUID();
            try {
                jdbc.sql("insert into knowledge_spaces (space_id, tenant_id, application_id, space_key, description, created_by) "
                                + "values (:id, :tenantId, :applicationId, :key, :description, :actor)")
                        .param("id", spaceId).param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                        .param("key", request.spaceKey()).param("description", request.description()).param("actor", caller.subject()).update();
                rebuildIndex(caller, spaceId, caller.subject());
                return space(caller, request.spaceKey()).orElseThrow();
            } catch (DuplicateKeyException exception) {
                throw ApiException.conflict("KNOWLEDGE_SPACE_EXISTS", "The knowledge space key is already registered.");
            }
        });
    }

    public List<KnowledgeSpaceView> spaces(Caller caller) {
        return transactions.execute(status -> {
            tenantScope.activate(caller);
            return jdbc.sql("select s.space_id, s.space_key, s.description, coalesce(i.revision, 0) active_revision, s.created_at, s.updated_at "
                            + "from knowledge_spaces s left join knowledge_index_revisions i on i.index_revision_id = s.active_index_revision_id "
                            + "where s.tenant_id = :tenantId and s.application_id = :applicationId order by s.space_key")
                    .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                    .query((row, index) -> spaceRow(row)).list();
        });
    }

    @Transactional(readOnly = true)
    public Optional<KnowledgeSpaceView> space(Caller caller, String spaceKey) {
        tenantScope.activate(caller);
        return jdbc.sql("select s.space_id, s.space_key, s.description, coalesce(i.revision, 0) active_revision, s.created_at, s.updated_at "
                        + "from knowledge_spaces s left join knowledge_index_revisions i on i.index_revision_id = s.active_index_revision_id "
                        + "where s.tenant_id = :tenantId and s.application_id = :applicationId and s.space_key = :key")
                .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId()).param("key", spaceKey)
                .query((row, index) -> spaceRow(row)).optional();
    }

    public KnowledgeDocumentView upsertDocument(Caller caller, String spaceKey, KnowledgeDocumentRequest request) {
        return transactions.execute(status -> {
            tenantScope.activate(caller);
            UUID spaceId = spaceId(caller, spaceKey);
            String lockKey = caller.tenantId() + "\u001f" + caller.applicationId() + "\u001f" + spaceId + "\u001f" + request.sourceKey();
            jdbc.sql("select pg_advisory_xact_lock(hashtextextended(:lockKey, 0))").param("lockKey", lockKey).query().singleRow();
            DocumentRow current = jdbc.sql("select d.document_id, d.current_revision, d.status, d.source_uri, d.title, r.content_hash from knowledge_documents d "
                            + "left join knowledge_document_revisions r on r.document_id = d.document_id and r.revision = d.current_revision "
                            + "where d.tenant_id = :tenantId and d.application_id = :applicationId and d.space_id = :spaceId and d.source_key = :sourceKey for update of d")
                    .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId()).param("spaceId", spaceId)
                    .param("sourceKey", request.sourceKey()).query((row, index) -> new DocumentRow(
                            row.getObject("document_id", UUID.class), row.getInt("current_revision"), row.getString("status"),
                            row.getString("content_hash"), row.getString("title"), row.getString("source_uri"))).optional().orElse(null);
            String hash = CapabilityRepository.sha256(request.content());
            if (current != null && hash.equals(current.contentHash()) && current.status().equals("ACTIVE") && request.title().equals(current.title()) && request.sourceUri().equals(current.sourceUri())) {
                return document(caller, spaceKey, request.sourceKey()).orElseThrow();
            }
            UUID documentId;
            int revision;
            if (current == null) {
                documentId = UUID.randomUUID();
                revision = 1;
                jdbc.sql("insert into knowledge_documents (document_id, tenant_id, application_id, space_id, source_key, title, source_uri, status, current_revision, created_by) "
                                + "values (:id, :tenantId, :applicationId, :spaceId, :sourceKey, :title, :sourceUri, 'ACTIVE', 1, :actor)")
                        .param("id", documentId).param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                        .param("spaceId", spaceId).param("sourceKey", request.sourceKey()).param("title", request.title())
                        .param("sourceUri", request.sourceUri()).param("actor", caller.subject()).update();
            } else {
                documentId = current.documentId();
                revision = current.currentRevision() + 1;
                jdbc.sql("update knowledge_documents set title = :title, source_uri = :sourceUri, status = 'ACTIVE', current_revision = :revision, updated_at = clock_timestamp() "
                                + "where document_id = :id and tenant_id = :tenantId and application_id = :applicationId")
                        .param("title", request.title()).param("sourceUri", request.sourceUri()).param("revision", revision)
                        .param("id", documentId).param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId()).update();
            }
            jdbc.sql("insert into knowledge_document_revisions (document_revision_id, tenant_id, application_id, document_id, revision, content_text, content_hash, created_by) "
                            + "values (:id, :tenantId, :applicationId, :documentId, :revision, :content, :hash, :actor)")
                    .param("id", UUID.randomUUID()).param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                    .param("documentId", documentId).param("revision", revision).param("content", request.content())
                    .param("hash", hash).param("actor", caller.subject()).update();
            rebuildIndex(caller, spaceId, caller.subject());
            return document(caller, spaceKey, request.sourceKey()).orElseThrow();
        });
    }

    public List<KnowledgeDocumentView> documents(Caller caller, String spaceKey) {
        return transactions.execute(status -> {
            tenantScope.activate(caller);
            UUID spaceId = spaceId(caller, spaceKey);
            return jdbc.sql("select d.document_id, d.source_key, d.title, d.source_uri, d.status, d.current_revision, r.content_hash, d.created_at, d.updated_at "
                            + "from knowledge_documents d left join knowledge_document_revisions r on r.document_id = d.document_id and r.revision = d.current_revision "
                            + "where d.tenant_id = :tenantId and d.application_id = :applicationId and d.space_id = :spaceId and knowledge_can_read(d.document_id, :subject) order by d.source_key").param("subject", caller.subject())
                    .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId()).param("spaceId", spaceId)
                    .query((row, index) -> documentRow(row)).list();
        });
    }

    public void deleteDocument(Caller caller, String spaceKey, String sourceKey) {
        transactions.executeWithoutResult(status -> {
            tenantScope.activate(caller);
            UUID spaceId = spaceId(caller, spaceKey);
            int changed = jdbc.sql("update knowledge_documents set status = 'DELETED', updated_at = clock_timestamp() "
                            + "where tenant_id = :tenantId and application_id = :applicationId and space_id = :spaceId and source_key = :sourceKey")
                    .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId()).param("spaceId", spaceId)
                    .param("sourceKey", sourceKey).update();
            if (changed != 1) {
                throw ApiException.notFound("KNOWLEDGE_DOCUMENT_NOT_FOUND", "The knowledge document is unavailable.");
            }
            rebuildIndex(caller, spaceId, caller.subject());
        });
    }

    public KnowledgeSpaceView activateIndex(Caller caller, String spaceKey, long targetRevision,
                                             long expectedCurrentRevision) {
        return transactions.execute(status -> {
            tenantScope.activate(caller);
            UUID spaceId = spaceId(caller, spaceKey);
            jdbc.sql("select pg_advisory_xact_lock(hashtextextended(:lockKey, 0))")
                    .param("lockKey", caller.tenantId() + "\u001f" + caller.applicationId() + "\u001f" + spaceId)
                    .query().singleRow();
            jdbc.sql("select space_id from knowledge_spaces where space_id = :spaceId for update")
                    .param("spaceId", spaceId).query(UUID.class).single();
            Long currentRevision = jdbc.sql("select coalesce(i.revision, 0) from knowledge_spaces s "
                            + "left join knowledge_index_revisions i on i.index_revision_id = s.active_index_revision_id "
                            + "where s.space_id = :spaceId")
                    .param("spaceId", spaceId).query(Long.class).single();
            if (currentRevision != expectedCurrentRevision) {
                throw ApiException.conflict("KNOWLEDGE_INDEX_CHANGED", "The active knowledge index changed before activation.");
            }
            UUID targetId = jdbc.sql("select index_revision_id from knowledge_index_revisions "
                            + "where space_id = :spaceId and revision = :revision and status in ('ACTIVE', 'SUPERSEDED')")
                    .param("spaceId", spaceId).param("revision", targetRevision).query(UUID.class).optional()
                    .orElseThrow(() -> ApiException.notFound("KNOWLEDGE_INDEX_NOT_FOUND", "The requested knowledge index revision is unavailable."));
            jdbc.sql("update knowledge_index_revisions set status = 'SUPERSEDED' "
                            + "where space_id = :spaceId and status = 'ACTIVE'")
                    .param("spaceId", spaceId).update();
            jdbc.sql("update knowledge_index_revisions set status = 'ACTIVE', activated_at = clock_timestamp() "
                            + "where index_revision_id = :targetId")
                    .param("targetId", targetId).update();
            jdbc.sql("update knowledge_spaces set active_index_revision_id = :targetId, updated_at = clock_timestamp() "
                            + "where space_id = :spaceId")
                    .param("targetId", targetId).param("spaceId", spaceId).update();
            jdbc.sql("insert into platform_audit_events (tenant_id, application_id, actor, action, resource_type, resource_id, detail) "
                            + "values (:tenantId, :applicationId, :actor, 'KNOWLEDGE_INDEX_ACTIVATED', 'KNOWLEDGE_SPACE', :spaceId, "
                            + "jsonb_build_object('previousRevision', :previousRevision, 'activeRevision', :targetRevision))")
                    .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                    .param("actor", caller.subject()).param("spaceId", spaceId.toString())
                    .param("previousRevision", currentRevision).param("targetRevision", targetRevision).update();
            return space(caller, spaceKey).orElseThrow();
        });
    }

    public void replaceAcl(Caller caller, String spaceKey, UUID id, KnowledgeAcl acl) {
        caller.require("knowledge.manage");
        if (acl.applicationWide() && !acl.readers().isEmpty()) {
            throw ApiException.badRequest("INVALID_ACL", "Application-wide access requires an empty readers list.");
        }
        transactions.executeWithoutResult(status -> {
            tenantScope.activate(caller);
            UUID space = spaceId(caller, spaceKey);
            int changed = jdbc.sql("""
                    update knowledge_documents set readers = case when :allReaders then null else cast(:readers as text[]) end,
                        updated_at = clock_timestamp()
                    where document_id = :id and space_id = :space and status = 'ACTIVE'
                    """).param("allReaders", acl.applicationWide()).param("readers", acl.readers().toArray(String[]::new))
                    .param("id", id).param("space", space).update();
            if (changed != 1) {
                throw ApiException.notFound("KNOWLEDGE_DOCUMENT_NOT_FOUND", "The document is unavailable.");
            }
            jdbc.sql("update knowledge_spaces set updated_at = clock_timestamp() where space_id = :space")
                    .param("space", space).update();
        });
    }

    private void rebuildIndex(Caller caller, UUID spaceId, String actor) {
        jdbc.sql("select space_id from knowledge_spaces where space_id = :spaceId for update")
                .param("spaceId", spaceId).query(UUID.class).single();
        Long revision = jdbc.sql("select coalesce(max(revision), 0) + 1 from knowledge_index_revisions where space_id = :spaceId")
                .param("spaceId", spaceId).query(Long.class).single();
        UUID indexId = UUID.randomUUID();
        jdbc.sql("insert into knowledge_index_revisions (index_revision_id, tenant_id, application_id, space_id, revision, status, created_by) "
                        + "values (:id, :tenantId, :applicationId, :spaceId, :revision, 'CANDIDATE', :actor)")
                .param("id", indexId).param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId())
                .param("spaceId", spaceId).param("revision", revision).param("actor", actor).update();
        jdbc.sql("""
                insert into knowledge_index_documents
                (tenant_id, application_id, index_revision_id, document_id, document_revision_id, chunk_index_id)
                select d.tenant_id, d.application_id, :indexId, d.document_id, r.document_revision_id,
                       coalesce(active.chunk_index_id, (select m.chunk_index_id from knowledge_index_documents m
                                 where m.document_revision_id = r.document_revision_id
                                 order by m.chunk_index_id limit 1), :indexId)
                from knowledge_documents d join knowledge_document_revisions r
                  on r.document_id = d.document_id and r.revision = d.current_revision
                join knowledge_spaces s on s.space_id = d.space_id
                left join knowledge_index_documents active on active.index_revision_id = s.active_index_revision_id
                    and active.document_id = d.document_id and active.document_revision_id = r.document_revision_id
                where d.space_id = :space and d.status = 'ACTIVE'
                """).param("indexId", indexId).param("space", spaceId).update();
        List<ContentRow> contents = jdbc.sql("""
                select m.document_id, m.document_revision_id, r.content_text
                from knowledge_index_documents m join knowledge_document_revisions r using (document_revision_id)
                where m.index_revision_id = :indexId and m.chunk_index_id = :indexId
                """).param("indexId", indexId)
                .query((row, index) -> new ContentRow(row.getObject("document_id", UUID.class), row.getObject("document_revision_id", UUID.class), row.getString("content_text"))).list();
        for (ContentRow content : contents) {
            int ordinal = 0;
            for (Chunk chunk : chunks(content.text())) {
                jdbc.sql("insert into knowledge_chunks (tenant_id, application_id, index_revision_id, document_id, document_revision_id, ordinal, content_text, start_offset, end_offset) "
                                + "values (:tenantId, :applicationId, :indexId, :documentId, :documentRevisionId, :ordinal, :text, :startOffset, :endOffset)")
                        .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId()).param("indexId", indexId)
                        .param("documentId", content.documentId()).param("documentRevisionId", content.documentRevisionId())
                        .param("ordinal", ++ordinal).param("text", chunk.text()).param("startOffset", chunk.start()).param("endOffset", chunk.end()).update();
            }
        }
        jdbc.sql("update knowledge_index_revisions set status = 'SUPERSEDED' where space_id = :spaceId and status = 'ACTIVE'")
                .param("spaceId", spaceId).update();
        jdbc.sql("update knowledge_index_revisions set status = 'ACTIVE', activated_at = clock_timestamp() where index_revision_id = :id")
                .param("id", indexId).update();
        jdbc.sql("update knowledge_spaces set active_index_revision_id = :indexId, updated_at = clock_timestamp() where space_id = :spaceId")
                .param("indexId", indexId).param("spaceId", spaceId).update();
    }

    private List<Chunk> chunks(String text) {
        int max = 800;
        int overlap = 100;
        List<Chunk> chunks = new java.util.ArrayList<>();
        int start = 0;
        while (start < text.length()) {
            int end = Math.min(text.length(), start + max);
            if (end < text.length()) {
                int boundary = Math.max(start + 200, Math.max(text.lastIndexOf('\n', end), text.lastIndexOf(' ', end)));
                if (boundary > start) {
                    end = boundary;
                }
            }
            String value = text.substring(start, end).strip();
            if (!value.isEmpty()) {
                int leading = text.substring(start, end).indexOf(value);
                chunks.add(new Chunk(start + leading, start + leading + value.length(), value));
            }
            if (end >= text.length()) {
                break;
            }
            start = Math.max(start + 1, end - overlap);
        }
        return chunks;
    }

    private UUID spaceId(Caller caller, String key) {
        return jdbc.sql("select space_id from knowledge_spaces where tenant_id = :tenantId and application_id = :applicationId and space_key = :key")
                .param("tenantId", caller.tenantId()).param("applicationId", caller.applicationId()).param("key", key).query(UUID.class).optional()
                .orElseThrow(() -> ApiException.notFound("KNOWLEDGE_SPACE_NOT_FOUND", "The knowledge space is unavailable."));
    }

    private Optional<KnowledgeDocumentView> document(Caller caller, String spaceKey, String sourceKey) {
        UUID spaceId = spaceId(caller, spaceKey);
        return jdbc.sql("select d.document_id, d.source_key, d.title, d.source_uri, d.status, d.current_revision, r.content_hash, d.created_at, d.updated_at from knowledge_documents d left join knowledge_document_revisions r on r.document_id = d.document_id and r.revision = d.current_revision where d.space_id = :spaceId and d.source_key = :sourceKey")
                .param("spaceId", spaceId).param("sourceKey", sourceKey).query((row, index) -> documentRow(row)).optional();
    }

    private KnowledgeSpaceView spaceRow(java.sql.ResultSet row) throws java.sql.SQLException {
        return new KnowledgeSpaceView(row.getObject("space_id", UUID.class), row.getString("space_key"), row.getString("description"),
                row.getLong("active_revision"), row.getObject("created_at", OffsetDateTime.class).toInstant(), row.getObject("updated_at", OffsetDateTime.class).toInstant());
    }

    private KnowledgeDocumentView documentRow(java.sql.ResultSet row) throws java.sql.SQLException {
        return new KnowledgeDocumentView(row.getObject("document_id", UUID.class), row.getString("source_key"), row.getString("title"),
                row.getString("source_uri"), row.getString("status"), row.getInt("current_revision"), row.getString("content_hash"),
                row.getObject("created_at", OffsetDateTime.class).toInstant(), row.getObject("updated_at", OffsetDateTime.class).toInstant());
    }

    private record DocumentRow(UUID documentId, int currentRevision, String status, String contentHash, String title, String sourceUri) {}
    private record ContentRow(UUID documentId, UUID documentRevisionId, String text) {}
    private record Chunk(int start, int end, String text) {}
}
