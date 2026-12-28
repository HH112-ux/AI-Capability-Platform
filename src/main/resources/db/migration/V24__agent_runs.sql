-- Separate namespace: publishing a workflow with the same name cannot inherit an agent grant.
CREATE TABLE platform_agent_grants (
    tenant_id varchar(128) NOT NULL,
    application_id varchar(128) NOT NULL,
    tool_id uuid NOT NULL,
    submitter varchar(256) NOT NULL CHECK (btrim(submitter) <> ''),
    reviewer varchar(256),
    target varchar(500),
    enabled boolean NOT NULL DEFAULT true,
    PRIMARY KEY (tenant_id, application_id, tool_id, submitter),
    FOREIGN KEY (tool_id, tenant_id, application_id)
        REFERENCES platform_tools(tool_id, tenant_id, application_id),
    CHECK ((reviewer IS NULL AND target IS NULL) OR
           (reviewer IS NOT NULL AND btrim(reviewer) <> '' AND reviewer <> submitter
            AND target IS NOT NULL AND btrim(target) <> ''))
);
ALTER TABLE platform_agent_grants ENABLE ROW LEVEL SECURITY;
ALTER TABLE platform_agent_grants FORCE ROW LEVEL SECURITY;
CREATE POLICY agent_grants_read ON platform_agent_grants FOR SELECT
    USING (platform_tenant_context_matches(tenant_id, application_id));
CREATE POLICY agent_grants_lock ON platform_agent_grants FOR UPDATE
    USING (platform_tenant_context_matches(tenant_id, application_id)) WITH CHECK (false);

CREATE TABLE platform_agent_runs (
    agent_run_id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id varchar(128) NOT NULL,
    application_id varchar(128) NOT NULL,
    submitted_by varchar(256) NOT NULL,
    issued_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL,
    may_propose boolean NOT NULL,
    idempotency_key varchar(256) NOT NULL,
    request jsonb NOT NULL,
    state jsonb NOT NULL,
    reviewer varchar(256),
    status varchar(32) NOT NULL CHECK (status IN ('RUNNING','WAITING_APPROVAL','SUCCEEDED','STOPPED','CANCELLED')),
    created_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    deadline_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id, application_id) REFERENCES platform_applications(tenant_id, application_id),
    UNIQUE (agent_run_id, tenant_id, application_id),
    UNIQUE (tenant_id, application_id, submitted_by, idempotency_key)
);
CREATE INDEX agent_ready ON platform_agent_runs(updated_at,agent_run_id)
    WHERE status IN ('RUNNING','WAITING_APPROVAL');
ALTER TABLE platform_agent_runs ENABLE ROW LEVEL SECURITY;
ALTER TABLE platform_agent_runs FORCE ROW LEVEL SECURITY;
CREATE POLICY agent_scope ON platform_agent_runs
    USING (platform_tenant_context_matches(tenant_id, application_id))
    WITH CHECK (platform_tenant_context_matches(tenant_id, application_id));
CREATE TRIGGER agent_require_scope BEFORE INSERT OR UPDATE OR DELETE ON platform_agent_runs
    FOR EACH ROW EXECUTE FUNCTION platform_guard_current_scope();

-- A single final draft per task. Decisions remain immutable under the W02 trigger.
ALTER TABLE platform_tool_proposals ADD COLUMN agent_run_id uuid UNIQUE,
    ADD FOREIGN KEY (agent_run_id,tenant_id,application_id)
        REFERENCES platform_agent_runs(agent_run_id,tenant_id,application_id),
    ADD CHECK (agent_run_id IS NULL OR workflow_run_id IS NULL);

-- Local, bounded steps hold this lock through the receipt and checkpoint commit.
CREATE FUNCTION platform_next_agent() RETURNS TABLE(id uuid, tenant varchar, app varchar)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public AS $function$
BEGIN
    IF session_user <> 'platform_runtime' THEN
        RAISE EXCEPTION 'agent polling restricted' USING ERRCODE = '42501';
    END IF;
    RETURN QUERY SELECT r.agent_run_id, r.tenant_id, r.application_id
        FROM public.platform_agent_runs r
        WHERE r.status IN ('RUNNING','WAITING_APPROVAL')
        ORDER BY r.updated_at,r.agent_run_id LIMIT 1 FOR NO KEY UPDATE SKIP LOCKED;
END;
$function$;
REVOKE ALL ON FUNCTION platform_next_agent() FROM PUBLIC;
DO $block$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'platform_runtime') THEN
        REVOKE ALL ON platform_agent_grants,platform_agent_runs FROM platform_runtime;
        GRANT SELECT,UPDATE(enabled) ON platform_agent_grants TO platform_runtime;
        GRANT SELECT,INSERT,UPDATE(state,reviewer,status,updated_at) ON platform_agent_runs TO platform_runtime;
        GRANT INSERT(agent_run_id) ON platform_tool_proposals TO platform_runtime;
        GRANT EXECUTE ON FUNCTION platform_next_agent() TO platform_runtime;
    END IF;
END;
$block$;
