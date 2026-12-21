ALTER TABLE knowledge_document_revisions
    ADD CONSTRAINT knowledge_revision_file_scope UNIQUE (tenant_id, application_id, document_id, revision);

CREATE TABLE knowledge_file_objects (
    tenant_id       varchar(128) NOT NULL,
    application_id  varchar(128) NOT NULL,
    document_id     uuid NOT NULL,
    revision        integer NOT NULL,
    filename        varchar(255) NOT NULL,
    media_type      varchar(128) NOT NULL,
    object_sha256   char(64) NOT NULL,
    object_bytes    bytea NOT NULL,
    created_by      varchar(256) NOT NULL,
    created_at      timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (document_id, revision),
    FOREIGN KEY (tenant_id, application_id, document_id, revision)
        REFERENCES knowledge_document_revisions (tenant_id, application_id, document_id, revision),
    CHECK (octet_length(object_bytes) BETWEEN 1 AND 10485760),
    CHECK (object_sha256 = encode(sha256(object_bytes), 'hex'))
);

ALTER TABLE knowledge_file_objects ENABLE ROW LEVEL SECURITY;
ALTER TABLE knowledge_file_objects FORCE ROW LEVEL SECURITY;
CREATE POLICY knowledge_file_objects_scope ON knowledge_file_objects
    USING (platform_tenant_context_matches(tenant_id, application_id))
    WITH CHECK (platform_tenant_context_matches(tenant_id, application_id));
CREATE TRIGGER knowledge_file_objects_scope_guard
    BEFORE INSERT OR UPDATE OR DELETE ON knowledge_file_objects
    FOR EACH ROW EXECUTE FUNCTION platform_guard_current_scope();

DO $block$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'platform_runtime') THEN
        REVOKE ALL ON knowledge_file_objects FROM platform_runtime;
        GRANT SELECT, INSERT ON knowledge_file_objects TO platform_runtime;
    END IF;
END;
$block$;
