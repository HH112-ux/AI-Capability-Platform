CREATE TABLE platform_objects (
    object_id       uuid PRIMARY KEY,
    tenant_id       varchar(128) NOT NULL,
    application_id  varchar(128) NOT NULL,
    provider        varchar(16) NOT NULL,
    storage_key     varchar(1024) NOT NULL,
    filename        varchar(255) NOT NULL,
    media_type      varchar(128) NOT NULL,
    object_sha256   char(64) NOT NULL,
    object_bytes    bigint NOT NULL,
    status          varchar(16) NOT NULL,
    created_by      varchar(256) NOT NULL,
    created_at      timestamptz NOT NULL DEFAULT clock_timestamp(),
    committed_at    timestamptz,
    delete_after    timestamptz,
    CHECK (provider IN ('POSTGRES', 'FILESYSTEM', 'S3')),
    CHECK (status IN ('STAGED', 'COMMITTED', 'DELETED')),
    CHECK (object_bytes BETWEEN 1 AND 10485760),
    CHECK ((status = 'DELETED') = (delete_after IS NOT NULL)),
    UNIQUE (provider, storage_key)
);

CREATE TABLE platform_object_bytes (
    object_id        uuid PRIMARY KEY REFERENCES platform_objects(object_id),
    tenant_id        varchar(128) NOT NULL,
    application_id   varchar(128) NOT NULL,
    object_bytes     bytea NOT NULL,
    CHECK (octet_length(object_bytes) BETWEEN 1 AND 10485760)
);

ALTER TABLE platform_objects ENABLE ROW LEVEL SECURITY;
ALTER TABLE platform_objects FORCE ROW LEVEL SECURITY;
CREATE POLICY platform_objects_scope ON platform_objects
    USING (platform_tenant_context_matches(tenant_id, application_id))
    WITH CHECK (platform_tenant_context_matches(tenant_id, application_id));

ALTER TABLE platform_object_bytes ENABLE ROW LEVEL SECURITY;
ALTER TABLE platform_object_bytes FORCE ROW LEVEL SECURITY;
CREATE POLICY platform_object_bytes_scope ON platform_object_bytes
    USING (platform_tenant_context_matches(tenant_id, application_id))
    WITH CHECK (platform_tenant_context_matches(tenant_id, application_id));

CREATE TABLE knowledge_document_object_links (
    tenant_id       varchar(128) NOT NULL,
    application_id  varchar(128) NOT NULL,
    document_id     uuid NOT NULL,
    revision        integer NOT NULL,
    object_id       uuid NOT NULL REFERENCES platform_objects(object_id),
    PRIMARY KEY (document_id, revision),
    FOREIGN KEY (tenant_id, application_id, document_id, revision)
        REFERENCES knowledge_document_revisions(tenant_id, application_id, document_id, revision)
);

ALTER TABLE knowledge_document_object_links ENABLE ROW LEVEL SECURITY;
ALTER TABLE knowledge_document_object_links FORCE ROW LEVEL SECURITY;
CREATE POLICY knowledge_document_object_links_scope ON knowledge_document_object_links
    USING (platform_tenant_context_matches(tenant_id, application_id))
    WITH CHECK (platform_tenant_context_matches(tenant_id, application_id));

DO $block$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'platform_runtime') THEN
        REVOKE ALL ON platform_objects, platform_object_bytes,
            knowledge_document_object_links FROM platform_runtime;
        GRANT SELECT, INSERT, UPDATE ON platform_objects,
            knowledge_document_object_links TO platform_runtime;
        GRANT SELECT, INSERT, UPDATE, DELETE ON platform_object_bytes TO platform_runtime;
    END IF;
END;
$block$;
