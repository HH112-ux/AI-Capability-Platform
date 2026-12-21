-- real[] keeps the lexical-only deployment independent of the vector extension.
CREATE TABLE knowledge_chunk_embeddings (
    tenant_id varchar(128) NOT NULL,
    application_id varchar(128) NOT NULL,
    chunk_id uuid NOT NULL REFERENCES knowledge_chunks(chunk_id) ON DELETE CASCADE,
    model_id varchar(160) NOT NULL,
    embedding real[] NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (chunk_id, model_id),
    FOREIGN KEY (tenant_id, application_id) REFERENCES platform_applications(tenant_id, application_id),
    CHECK (array_ndims(embedding) = 1 AND cardinality(embedding) = 1536
           AND array_position(embedding, NULL) IS NULL)
);
ALTER TABLE knowledge_chunk_embeddings ENABLE ROW LEVEL SECURITY;
ALTER TABLE knowledge_chunk_embeddings FORCE ROW LEVEL SECURITY;
CREATE POLICY knowledge_chunk_embeddings_scope ON knowledge_chunk_embeddings
    USING (platform_tenant_context_matches(tenant_id, application_id))
    WITH CHECK (platform_tenant_context_matches(tenant_id, application_id));
CREATE TRIGGER knowledge_chunk_embeddings_require_scope
    BEFORE INSERT OR UPDATE OR DELETE ON knowledge_chunk_embeddings
    FOR EACH ROW EXECUTE FUNCTION platform_guard_current_scope();

DO $block$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'platform_runtime') THEN
        REVOKE ALL ON knowledge_chunk_embeddings FROM platform_runtime;
        GRANT SELECT, INSERT ON knowledge_chunk_embeddings TO platform_runtime;
    END IF;

    IF EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'vector' AND extnamespace = 'public'::regnamespace) THEN
        CREATE INDEX knowledge_chunk_embeddings_hnsw ON knowledge_chunk_embeddings
            USING hnsw ((embedding::public.vector(1536)) public.vector_cosine_ops);
    END IF;
END;
$block$;
