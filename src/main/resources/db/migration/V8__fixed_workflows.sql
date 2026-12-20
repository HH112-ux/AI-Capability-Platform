CREATE TABLE platform_workflows (
    workflow_id       uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id         varchar(128) NOT NULL,
    application_id    varchar(128) NOT NULL,
    workflow_key      varchar(128) NOT NULL,
    version           integer NOT NULL,
    name              varchar(200) NOT NULL,
    description       varchar(2000) NOT NULL DEFAULT '',
    input_schema      jsonb NOT NULL,
    output_schema     jsonb NOT NULL,
    status            varchar(24) NOT NULL DEFAULT 'ACTIVE',
    created_by        varchar(256) NOT NULL,
    created_at        timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id, application_id)
        REFERENCES platform_applications(tenant_id, application_id),
    UNIQUE (tenant_id, application_id, workflow_key, version),
    UNIQUE (workflow_id, tenant_id, application_id),
    CHECK (version > 0),
    CHECK (status IN ('ACTIVE', 'DISABLED'))
);

CREATE TABLE platform_workflow_steps (
    workflow_id          uuid NOT NULL,
    tenant_id            varchar(128) NOT NULL,
    application_id       varchar(128) NOT NULL,
    ordinal              integer NOT NULL,
    step_key             varchar(64) NOT NULL,
    capability_id        varchar(64) NOT NULL,
    capability_version   integer NOT NULL,
    binding_revision     bigint NOT NULL,
    input_template       jsonb NOT NULL,
    created_at           timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (workflow_id, ordinal),
    UNIQUE (workflow_id, step_key),
    FOREIGN KEY (workflow_id, tenant_id, application_id)
        REFERENCES platform_workflows(workflow_id, tenant_id, application_id) ON DELETE CASCADE,
    FOREIGN KEY (tenant_id, application_id, capability_id, capability_version, binding_revision)
        REFERENCES application_capability_bindings(tenant_id, application_id, capability_id, version, binding_revision),
    CHECK (ordinal > 0)
);

CREATE TABLE platform_workflow_runs (
    workflow_run_id     uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id           varchar(128) NOT NULL,
    application_id      varchar(128) NOT NULL,
    workflow_id         uuid NOT NULL,
    submitted_by        varchar(256) NOT NULL,
    idempotency_key     varchar(256) NOT NULL,
    request_hash        char(64) NOT NULL,
    input_json          jsonb NOT NULL,
    output_json         jsonb,
    step_results_json   jsonb NOT NULL DEFAULT '{}'::jsonb,
    current_step        integer NOT NULL DEFAULT 0,
    event_sequence      bigint NOT NULL DEFAULT 0,
    current_run_id      uuid,
    status              varchar(24) NOT NULL DEFAULT 'QUEUED',
    error_code          varchar(96),
    error_message       varchar(2000),
    lease_owner         varchar(160),
    lease_epoch         bigint NOT NULL DEFAULT 0,
    lease_expires_at    timestamptz,
    next_poll_at        timestamptz NOT NULL DEFAULT clock_timestamp(),
    deadline_at         timestamptz NOT NULL DEFAULT (clock_timestamp() + interval '5 minutes'),
    created_at          timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at          timestamptz NOT NULL DEFAULT clock_timestamp(),
    completed_at        timestamptz,
    FOREIGN KEY (workflow_id, tenant_id, application_id)
        REFERENCES platform_workflows(workflow_id, tenant_id, application_id),
    UNIQUE (workflow_run_id, tenant_id, application_id),
    FOREIGN KEY (current_run_id, tenant_id, application_id)
        REFERENCES ai_runs(run_id, tenant_id, application_id),
    UNIQUE (tenant_id, application_id, workflow_id, submitted_by, idempotency_key),
    CHECK (current_step >= 0 AND event_sequence >= 0),
    CHECK (lease_epoch >= 0),
    CHECK (status IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED', 'TIMED_OUT'))
);

CREATE INDEX platform_workflow_runs_ready
    ON platform_workflow_runs (next_poll_at, created_at)
    WHERE status IN ('QUEUED', 'RUNNING');

CREATE TABLE platform_workflow_run_events (
    workflow_run_id  uuid NOT NULL,
    tenant_id        varchar(128) NOT NULL,
    application_id   varchar(128) NOT NULL,
    event_sequence   bigint NOT NULL,
    event_type       varchar(48) NOT NULL,
    payload          jsonb NOT NULL,
    created_at       timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (workflow_run_id, event_sequence),
    FOREIGN KEY (workflow_run_id, tenant_id, application_id)
        REFERENCES platform_workflow_runs(workflow_run_id, tenant_id, application_id) ON DELETE CASCADE,
    CHECK (event_sequence > 0)
);

DO $block$
DECLARE table_name text;
BEGIN
    FOREACH table_name IN ARRAY ARRAY['platform_workflows', 'platform_workflow_steps',
                                      'platform_workflow_runs', 'platform_workflow_run_events'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', table_name);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', table_name);
        EXECUTE format('CREATE POLICY %I ON %I USING (platform_tenant_context_matches(tenant_id, application_id)) WITH CHECK (platform_tenant_context_matches(tenant_id, application_id))', table_name || '_tenant_isolation', table_name);
        EXECUTE format('CREATE TRIGGER %I BEFORE INSERT OR UPDATE OR DELETE ON %I FOR EACH ROW EXECUTE FUNCTION platform_guard_current_scope()', table_name || '_require_tenant_scope', table_name);
    END LOOP;
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'platform_runtime') THEN
        GRANT SELECT, INSERT, UPDATE ON platform_workflows, platform_workflow_steps,
            platform_workflow_runs, platform_workflow_run_events TO platform_runtime;
    END IF;
END;
$block$;

CREATE FUNCTION platform_claim_workflow_run(p_worker_id varchar, p_lease_seconds integer)
RETURNS TABLE(claimed_workflow_run_id uuid, claimed_tenant_id varchar,
              claimed_application_id varchar, claimed_epoch bigint)
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = pg_catalog, public
AS $function$
DECLARE selected_id uuid;
BEGIN
    IF session_user <> 'platform_runtime' THEN
        RAISE EXCEPTION 'workflow claim is restricted to platform_runtime' USING ERRCODE = '42501';
    END IF;
    SELECT r.workflow_run_id INTO selected_id
      FROM public.platform_workflow_runs r
     WHERE r.status IN ('QUEUED', 'RUNNING')
       AND r.next_poll_at <= clock_timestamp()
       AND (r.lease_expires_at IS NULL OR r.lease_expires_at <= clock_timestamp())
       AND r.deadline_at > clock_timestamp()
     ORDER BY r.next_poll_at, r.created_at, r.workflow_run_id
     FOR UPDATE OF r SKIP LOCKED
     LIMIT 1;
    IF selected_id IS NULL THEN
        RETURN;
    END IF;
    RETURN QUERY
    UPDATE public.platform_workflow_runs r
       SET status = 'RUNNING', lease_owner = p_worker_id,
           lease_epoch = lease_epoch + 1,
           lease_expires_at = clock_timestamp() + make_interval(secs => p_lease_seconds),
           updated_at = clock_timestamp()
     WHERE r.workflow_run_id = selected_id
     RETURNING r.workflow_run_id, r.tenant_id, r.application_id, r.lease_epoch;
END;
$function$;

REVOKE ALL ON FUNCTION platform_claim_workflow_run(varchar, integer) FROM PUBLIC;

CREATE FUNCTION platform_find_expired_workflow_runs(p_limit integer)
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
     WHERE r.status IN ('QUEUED', 'RUNNING') AND r.deadline_at <= clock_timestamp()
     ORDER BY r.deadline_at, r.created_at
     LIMIT greatest(1, least(p_limit, 500));
END;
$function$;

REVOKE ALL ON FUNCTION platform_find_expired_workflow_runs(integer) FROM PUBLIC;
DO $block$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'platform_runtime') THEN
        GRANT EXECUTE ON FUNCTION platform_claim_workflow_run(varchar, integer) TO platform_runtime;
        GRANT EXECUTE ON FUNCTION platform_find_expired_workflow_runs(integer) TO platform_runtime;
    END IF;
END;
$block$;
