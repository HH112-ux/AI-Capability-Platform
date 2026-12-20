CREATE TABLE knowledge_spaces (
    space_id                    uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id                   varchar(128) NOT NULL,
    application_id              varchar(128) NOT NULL,
    space_key                   varchar(128) NOT NULL,
    description                 varchar(2000) NOT NULL DEFAULT '',
    active_index_revision_id    uuid,
    created_by                  varchar(256) NOT NULL,
    created_at                  timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at                  timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id, application_id)
        REFERENCES platform_applications(tenant_id, application_id),
    UNIQUE (tenant_id, application_id, space_key)
);

CREATE TABLE knowledge_index_revisions (
    index_revision_id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id                   varchar(128) NOT NULL,
    application_id              varchar(128) NOT NULL,
    space_id                    uuid NOT NULL,
    revision                    bigint NOT NULL,
    status                      varchar(24) NOT NULL,
    created_by                  varchar(256) NOT NULL,
    created_at                  timestamptz NOT NULL DEFAULT clock_timestamp(),
    activated_at                timestamptz,
    FOREIGN KEY (tenant_id, application_id)
        REFERENCES platform_applications(tenant_id, application_id),
    FOREIGN KEY (space_id) REFERENCES knowledge_spaces(space_id),
    UNIQUE (space_id, revision),
    CHECK (status IN ('CANDIDATE', 'ACTIVE', 'SUPERSEDED'))
);

ALTER TABLE knowledge_spaces
    ADD CONSTRAINT knowledge_spaces_active_index_fk
    FOREIGN KEY (active_index_revision_id) REFERENCES knowledge_index_revisions(index_revision_id);

CREATE TABLE knowledge_documents (
    document_id                 uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id                   varchar(128) NOT NULL,
    application_id              varchar(128) NOT NULL,
    space_id                    uuid NOT NULL,
    source_key                  varchar(512) NOT NULL,
    title                       varchar(1000) NOT NULL,
    source_uri                  varchar(4000),
    status                      varchar(24) NOT NULL DEFAULT 'ACTIVE',
    current_revision            integer NOT NULL DEFAULT 0,
    created_by                  varchar(256) NOT NULL,
    created_at                  timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at                  timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id, application_id)
        REFERENCES platform_applications(tenant_id, application_id),
    FOREIGN KEY (space_id) REFERENCES knowledge_spaces(space_id),
    UNIQUE (space_id, source_key),
    CHECK (status IN ('ACTIVE', 'DELETED') AND current_revision >= 0)
);

CREATE TABLE knowledge_document_revisions (
    document_revision_id        uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id                   varchar(128) NOT NULL,
    application_id              varchar(128) NOT NULL,
    document_id                 uuid NOT NULL,
    revision                    integer NOT NULL,
    content_text                text NOT NULL,
    content_hash                char(64) NOT NULL,
    status                      varchar(24) NOT NULL DEFAULT 'ACTIVE',
    created_by                  varchar(256) NOT NULL,
    created_at                  timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id, application_id)
        REFERENCES platform_applications(tenant_id, application_id),
    FOREIGN KEY (document_id) REFERENCES knowledge_documents(document_id),
    UNIQUE (document_id, revision),
    CHECK (revision > 0 AND status IN ('ACTIVE', 'DELETED'))
);

CREATE TABLE knowledge_chunks (
    chunk_id                    uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id                   varchar(128) NOT NULL,
    application_id              varchar(128) NOT NULL,
    index_revision_id           uuid NOT NULL,
    document_id                 uuid NOT NULL,
    document_revision_id        uuid NOT NULL,
    ordinal                     integer NOT NULL,
    content_text                text NOT NULL,
    start_offset                integer NOT NULL,
    end_offset                  integer NOT NULL,
    search_vector               tsvector GENERATED ALWAYS AS (to_tsvector('simple'::regconfig, content_text)) STORED,
    FOREIGN KEY (tenant_id, application_id)
        REFERENCES platform_applications(tenant_id, application_id),
    FOREIGN KEY (index_revision_id) REFERENCES knowledge_index_revisions(index_revision_id) ON DELETE CASCADE,
    FOREIGN KEY (document_id) REFERENCES knowledge_documents(document_id),
    FOREIGN KEY (document_revision_id) REFERENCES knowledge_document_revisions(document_revision_id),
    UNIQUE (index_revision_id, document_id, ordinal),
    CHECK (ordinal > 0 AND start_offset >= 0 AND end_offset > start_offset)
);

CREATE INDEX knowledge_spaces_app ON knowledge_spaces (tenant_id, application_id, space_key);
CREATE INDEX knowledge_documents_space ON knowledge_documents (tenant_id, application_id, space_id, status);
CREATE INDEX knowledge_chunks_search ON knowledge_chunks USING GIN (search_vector);
CREATE INDEX knowledge_chunks_index ON knowledge_chunks (index_revision_id, document_id, ordinal);

DO $block$
DECLARE table_name text;
BEGIN
    FOREACH table_name IN ARRAY ARRAY['knowledge_spaces', 'knowledge_index_revisions', 'knowledge_documents',
                                      'knowledge_document_revisions', 'knowledge_chunks'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', table_name);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', table_name);
        EXECUTE format('CREATE POLICY %I ON %I USING (platform_tenant_context_matches(tenant_id, application_id)) WITH CHECK (platform_tenant_context_matches(tenant_id, application_id))', table_name || '_tenant_isolation', table_name);
        EXECUTE format('CREATE TRIGGER %I BEFORE INSERT OR UPDATE OR DELETE ON %I FOR EACH ROW EXECUTE FUNCTION platform_guard_current_scope()', table_name || '_require_tenant_scope', table_name);
    END LOOP;
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'platform_runtime') THEN
        GRANT SELECT, INSERT, UPDATE, DELETE ON knowledge_spaces, knowledge_index_revisions,
            knowledge_documents, knowledge_document_revisions, knowledge_chunks TO platform_runtime;
    END IF;
END;
$block$;
