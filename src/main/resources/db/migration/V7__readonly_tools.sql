CREATE TABLE platform_tools (
    tool_id                  uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id                varchar(128) NOT NULL,
    application_id           varchar(128) NOT NULL,
    tool_key                 varchar(128) NOT NULL,
    version                  integer NOT NULL,
    name                     varchar(200) NOT NULL,
    description              varchar(2000) NOT NULL DEFAULT '',
    effect                   varchar(24) NOT NULL,
    endpoint                 varchar(4000) NOT NULL,
    input_schema             jsonb NOT NULL,
    output_schema            jsonb NOT NULL,
    timeout_seconds          integer NOT NULL DEFAULT 30,
    max_response_characters  integer NOT NULL DEFAULT 120000,
    status                   varchar(24) NOT NULL DEFAULT 'ACTIVE',
    created_by               varchar(256) NOT NULL,
    created_at               timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at               timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id, application_id)
        REFERENCES platform_applications(tenant_id, application_id),
    UNIQUE (tenant_id, application_id, tool_key, version),
    UNIQUE (tool_id, tenant_id, application_id),
    CHECK (version > 0),
    CHECK (effect IN ('READ_ONLY', 'PROPOSAL', 'WRITE')),
    CHECK (status IN ('ACTIVE', 'DISABLED')),
    CHECK (timeout_seconds BETWEEN 1 AND 120),
    CHECK (max_response_characters BETWEEN 1 AND 1000000)
);

CREATE INDEX platform_tools_application ON platform_tools (tenant_id, application_id, tool_key, version);

CREATE TABLE platform_tool_invocations (
    invocation_id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id                varchar(128) NOT NULL,
    application_id           varchar(128) NOT NULL,
    tool_id                  uuid NOT NULL REFERENCES platform_tools(tool_id),
    tool_key                 varchar(128) NOT NULL,
    tool_version             integer NOT NULL,
    requested_by             varchar(256) NOT NULL,
    idempotency_key          varchar(256) NOT NULL,
    request_hash             char(64) NOT NULL,
    input_json               jsonb NOT NULL,
    status                   varchar(24) NOT NULL DEFAULT 'RUNNING',
    lease_epoch              bigint NOT NULL DEFAULT 1,
    lease_expires_at         timestamptz NOT NULL DEFAULT (clock_timestamp() + interval '30 seconds'),
    output_json              jsonb,
    validation_json          jsonb,
    provider_status          smallint,
    error_code               varchar(96),
    error_message            varchar(2000),
    started_at               timestamptz NOT NULL DEFAULT clock_timestamp(),
    completed_at             timestamptz,
    FOREIGN KEY (tenant_id, application_id)
        REFERENCES platform_applications(tenant_id, application_id),
    FOREIGN KEY (tool_id, tenant_id, application_id)
        REFERENCES platform_tools(tool_id, tenant_id, application_id),
    UNIQUE (tenant_id, application_id, tool_id, requested_by, idempotency_key),
    CHECK (status IN ('RUNNING', 'SUCCEEDED', 'FAILED')),
    CHECK (lease_epoch > 0),
    CHECK (provider_status IS NULL OR provider_status BETWEEN 100 AND 599)
);

CREATE INDEX platform_tool_invocations_recent
    ON platform_tool_invocations (tenant_id, application_id, started_at DESC);

DO $block$
DECLARE table_name text;
BEGIN
    FOREACH table_name IN ARRAY ARRAY['platform_tools', 'platform_tool_invocations'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', table_name);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', table_name);
        EXECUTE format('CREATE POLICY %I ON %I USING (platform_tenant_context_matches(tenant_id, application_id)) WITH CHECK (platform_tenant_context_matches(tenant_id, application_id))', table_name || '_tenant_isolation', table_name);
        EXECUTE format('CREATE TRIGGER %I BEFORE INSERT OR UPDATE OR DELETE ON %I FOR EACH ROW EXECUTE FUNCTION platform_guard_current_scope()', table_name || '_require_tenant_scope', table_name);
    END LOOP;
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'platform_runtime') THEN
        GRANT SELECT, INSERT, UPDATE ON platform_tools, platform_tool_invocations TO platform_runtime;
    END IF;
END;
$block$;
