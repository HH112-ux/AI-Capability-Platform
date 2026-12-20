ALTER TABLE platform_workflow_steps ADD COLUMN approval jsonb;

ALTER TABLE platform_tool_proposals
    ADD COLUMN workflow_run_id uuid,
    ADD COLUMN workflow_step_key varchar(64),
    ADD CHECK ((workflow_run_id IS NULL) = (workflow_step_key IS NULL)),
    ADD FOREIGN KEY (workflow_run_id, tenant_id, application_id)
        REFERENCES platform_workflow_runs (workflow_run_id, tenant_id, application_id),
    ADD UNIQUE (workflow_run_id, workflow_step_key),
    ADD UNIQUE (workflow_run_id, proposal_id);
DO $block$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'platform_runtime') THEN
        GRANT INSERT (workflow_run_id, workflow_step_key) ON platform_tool_proposals TO platform_runtime;
    END IF;
END;
$block$;

ALTER TABLE platform_workflow_runs
    DROP CONSTRAINT platform_workflow_runs_status_check,
    ADD COLUMN current_proposal_id uuid,
    ADD FOREIGN KEY (workflow_run_id, current_proposal_id)
        REFERENCES platform_tool_proposals (workflow_run_id, proposal_id),
    ADD CHECK (status IN ('QUEUED','RUNNING','WAITING_APPROVAL','SUCCEEDED','FAILED','CANCELLED','TIMED_OUT')),
    ADD CHECK (status <> 'WAITING_APPROVAL' OR (current_proposal_id IS NOT NULL AND current_run_id IS NULL
        AND lease_owner IS NULL AND lease_expires_at IS NULL));

CREATE INDEX platform_workflow_waiting ON platform_workflow_runs (deadline_at, current_proposal_id)
    WHERE status = 'WAITING_APPROVAL';

-- Waiting runs do not enter the normal claim queue. The deadline scanner also handles
-- a shorter proposal lifetime or a disabled approval tool, even after a restart.
CREATE OR REPLACE FUNCTION platform_find_expired_workflow_runs(p_limit integer)
RETURNS TABLE(expired_workflow_run_id uuid, expired_tenant_id varchar,
              expired_application_id varchar, expired_submitted_by varchar,
              expired_current_run_id uuid)
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = pg_catalog, public
AS $function$
BEGIN
    IF session_user <> 'platform_runtime' THEN
        RAISE EXCEPTION 'workflow expiry scan is restricted to platform_runtime' USING ERRCODE = '42501';
    END IF;
    RETURN QUERY
    SELECT r.workflow_run_id, r.tenant_id, r.application_id, r.submitted_by, r.current_run_id
      FROM public.platform_workflow_runs r
      LEFT JOIN public.platform_tool_proposals p ON p.proposal_id = r.current_proposal_id
      LEFT JOIN public.platform_tools t ON t.tool_id = p.tool_id
     WHERE (r.status IN ('QUEUED','RUNNING','WAITING_APPROVAL') AND r.deadline_at <= statement_timestamp())
        OR (r.status = 'WAITING_APPROVAL' AND (p.expires_at <= statement_timestamp() OR t.status <> 'ACTIVE'))
     ORDER BY r.deadline_at, r.created_at
     LIMIT greatest(1, least(p_limit, 500));
END;
$function$;
