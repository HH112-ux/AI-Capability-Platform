-- NULL preserves application visibility. An empty allowlist denies every reader.
ALTER TABLE knowledge_documents ADD COLUMN readers text[];
CREATE FUNCTION knowledge_can_read(id uuid, principal text) RETURNS boolean
LANGUAGE sql STABLE SECURITY INVOKER AS $$
    SELECT EXISTS (SELECT FROM knowledge_documents d WHERE d.document_id = id
        AND d.status = 'ACTIVE' AND (d.readers IS NULL OR principal = ANY(d.readers)))
$$;

CREATE TABLE knowledge_index_documents (
    tenant_id varchar(128) NOT NULL,
    application_id varchar(128) NOT NULL,
    index_revision_id uuid NOT NULL REFERENCES knowledge_index_revisions ON DELETE CASCADE,
    document_id uuid NOT NULL REFERENCES knowledge_documents,
    document_revision_id uuid NOT NULL REFERENCES knowledge_document_revisions,
    chunk_index_id uuid NOT NULL REFERENCES knowledge_index_revisions,
    PRIMARY KEY (index_revision_id, document_id)
);
-- Backfill all tenants under the migration owner inside the Flyway transaction.
ALTER TABLE knowledge_chunks NO FORCE ROW LEVEL SECURITY;
INSERT INTO knowledge_index_documents
SELECT DISTINCT tenant_id, application_id, index_revision_id, document_id, document_revision_id, index_revision_id
FROM knowledge_chunks;
ALTER TABLE knowledge_chunks FORCE ROW LEVEL SECURITY;
CREATE INDEX knowledge_membership_revision ON knowledge_index_documents(document_revision_id, chunk_index_id);
ALTER TABLE knowledge_index_documents ENABLE ROW LEVEL SECURITY;
ALTER TABLE knowledge_index_documents FORCE ROW LEVEL SECURITY;
CREATE POLICY knowledge_membership_scope ON knowledge_index_documents
    USING (platform_tenant_context_matches(tenant_id, application_id))
    WITH CHECK (platform_tenant_context_matches(tenant_id, application_id));
CREATE TRIGGER knowledge_membership_guard BEFORE INSERT OR UPDATE OR DELETE ON knowledge_index_documents
    FOR EACH ROW EXECUTE FUNCTION platform_guard_current_scope();
GRANT SELECT, INSERT ON knowledge_index_documents TO platform_runtime;
