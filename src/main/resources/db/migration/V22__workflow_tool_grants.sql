-- Provisioned by the operator. Existing workflow steps receive no implicit grant.
ALTER TABLE platform_workflow_steps ADD COLUMN read_tool jsonb;

CREATE TABLE platform_workflow_tool_grants (
    tenant_id varchar(128) NOT NULL,
    application_id varchar(128) NOT NULL,
    workflow_key varchar(128) NOT NULL,
    step_key varchar(64) NOT NULL,
    tool_id uuid NOT NULL,
    capability_id varchar(64) NOT NULL,
    capability_version integer NOT NULL CHECK (capability_version > 0),
    submitter varchar(256) NOT NULL CHECK (btrim(submitter) <> ''),
    reviewer varchar(256),
    target varchar(500),
    enabled boolean NOT NULL DEFAULT true,
    PRIMARY KEY (tenant_id, application_id, workflow_key, step_key, tool_id, submitter),
    FOREIGN KEY (tool_id, tenant_id, application_id)
        REFERENCES platform_tools(tool_id, tenant_id, application_id),
    CHECK ((reviewer IS NULL AND target IS NULL) OR
           (reviewer IS NOT NULL AND btrim(reviewer) <> '' AND reviewer <> submitter
            AND target IS NOT NULL AND btrim(target) <> ''))
);
ALTER TABLE platform_workflow_tool_grants ENABLE ROW LEVEL SECURITY;
ALTER TABLE platform_workflow_tool_grants FORCE ROW LEVEL SECURITY;
CREATE POLICY workflow_grants_read ON platform_workflow_tool_grants FOR SELECT
    USING (platform_tenant_context_matches(tenant_id, application_id));
-- Row locks also consult UPDATE USING. No new row version can pass the check.
CREATE POLICY workflow_grants_lock ON platform_workflow_tool_grants FOR UPDATE
    USING (platform_tenant_context_matches(tenant_id, application_id)) WITH CHECK (false);
DO $block$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'platform_runtime') THEN
        -- FOR SHARE requires UPDATE privilege on one column.
        GRANT SELECT, UPDATE(enabled) ON platform_workflow_tool_grants TO platform_runtime;
    END IF;
END;
$block$;
