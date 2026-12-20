CREATE TABLE platform_evaluation_datasets (
    dataset_id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id           varchar(128) NOT NULL,
    application_id      varchar(128) NOT NULL,
    dataset_key         varchar(128) NOT NULL,
    revision            integer NOT NULL,
    description         varchar(2000) NOT NULL DEFAULT '',
    case_count          integer NOT NULL,
    created_by          varchar(256) NOT NULL,
    created_at          timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id, application_id)
        REFERENCES platform_applications(tenant_id, application_id),
    UNIQUE (tenant_id, application_id, dataset_key, revision),
    CHECK (revision > 0 AND case_count BETWEEN 1 AND 500)
);

CREATE TABLE platform_evaluation_cases (
    case_id             uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    dataset_id          uuid NOT NULL,
    tenant_id           varchar(128) NOT NULL,
    application_id      varchar(128) NOT NULL,
    ordinal             integer NOT NULL,
    input_json          jsonb NOT NULL,
    expected_output_json jsonb NOT NULL,
    expected_outcome    varchar(48) NOT NULL DEFAULT 'COMPLETE',
    weight              integer NOT NULL DEFAULT 1,
    created_at          timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (dataset_id) REFERENCES platform_evaluation_datasets(dataset_id) ON DELETE CASCADE,
    FOREIGN KEY (tenant_id, application_id)
        REFERENCES platform_applications(tenant_id, application_id),
    UNIQUE (dataset_id, ordinal),
    CHECK (ordinal > 0 AND weight BETWEEN 1 AND 100)
);

CREATE TABLE platform_evaluation_runs (
    evaluation_run_id   uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id           varchar(128) NOT NULL,
    application_id      varchar(128) NOT NULL,
    dataset_id          uuid NOT NULL,
    capability_id       varchar(128) NOT NULL,
    capability_version  integer NOT NULL,
    binding_revision    bigint NOT NULL,
    contract_hash       char(64) NOT NULL,
    status              varchar(24) NOT NULL DEFAULT 'QUEUED',
    total_cases         integer NOT NULL,
    passed_cases        integer NOT NULL DEFAULT 0,
    failed_cases        integer NOT NULL DEFAULT 0,
    weighted_score      numeric(8,5),
    minimum_score       numeric(8,5) NOT NULL DEFAULT 0.80000,
    deadline_at         timestamptz NOT NULL,
    lease_owner         varchar(160),
    lease_epoch         bigint NOT NULL DEFAULT 0,
    lease_expires_at    timestamptz,
    error_code          varchar(96),
    error_message       varchar(2000),
    created_by          varchar(256) NOT NULL,
    created_at          timestamptz NOT NULL DEFAULT clock_timestamp(),
    started_at          timestamptz,
    completed_at        timestamptz,
    FOREIGN KEY (tenant_id, application_id)
        REFERENCES platform_applications(tenant_id, application_id),
    FOREIGN KEY (dataset_id) REFERENCES platform_evaluation_datasets(dataset_id),
    FOREIGN KEY (tenant_id, application_id, capability_id, capability_version, binding_revision)
        REFERENCES application_capability_bindings(tenant_id, application_id, capability_id, version, binding_revision),
    UNIQUE (tenant_id, application_id, evaluation_run_id),
    CHECK (status IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED', 'TIMED_OUT')),
    CHECK (total_cases BETWEEN 1 AND 500 AND passed_cases >= 0 AND failed_cases >= 0
        AND minimum_score BETWEEN 0 AND 1),
    CHECK (lease_epoch >= 0)
);

CREATE TABLE platform_evaluation_results (
    evaluation_run_id   uuid NOT NULL,
    case_id             uuid NOT NULL,
    tenant_id           varchar(128) NOT NULL,
    application_id      varchar(128) NOT NULL,
    status              varchar(16) NOT NULL,
    outcome             varchar(48),
    score               numeric(8,5) NOT NULL DEFAULT 0,
    output_json         jsonb,
    validation_json     jsonb,
    expected_output_json jsonb NOT NULL,
    error_code          varchar(96),
    error_message       varchar(2000),
    duration_millis     bigint,
    created_at          timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (evaluation_run_id, case_id),
    FOREIGN KEY (evaluation_run_id, tenant_id, application_id)
        REFERENCES platform_evaluation_runs(evaluation_run_id, tenant_id, application_id) ON DELETE CASCADE,
    FOREIGN KEY (case_id) REFERENCES platform_evaluation_cases(case_id),
    CHECK (status IN ('PASSED', 'FAILED', 'ERROR')),
    CHECK (score >= 0 AND score <= 1)
);

CREATE INDEX platform_evaluation_datasets_app
    ON platform_evaluation_datasets (tenant_id, application_id, dataset_key, revision DESC);
CREATE INDEX platform_evaluation_runs_ready
    ON platform_evaluation_runs (status, created_at)
    WHERE status = 'QUEUED';
CREATE INDEX platform_evaluation_results_run
    ON platform_evaluation_results (tenant_id, application_id, evaluation_run_id);

CREATE FUNCTION platform_claim_evaluation(p_worker_id varchar, p_lease_seconds integer)
RETURNS TABLE(claimed_evaluation_run_id uuid, claimed_tenant_id varchar, claimed_application_id varchar, claimed_epoch bigint)
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = pg_catalog, public
AS $function$
DECLARE selected_run uuid;
BEGIN
    IF session_user <> 'platform_runtime' THEN
        RAISE EXCEPTION 'evaluation claim is restricted to platform_runtime' USING ERRCODE = '42501';
    END IF;
    SELECT evaluation_run_id INTO selected_run
      FROM public.platform_evaluation_runs
     WHERE ((status = 'QUEUED') OR (status = 'RUNNING' AND lease_expires_at <= clock_timestamp()))
       AND deadline_at > clock_timestamp()
     ORDER BY created_at, evaluation_run_id
     FOR UPDATE SKIP LOCKED
     LIMIT 1;
    IF selected_run IS NULL THEN
        RETURN;
    END IF;
    RETURN QUERY
    UPDATE public.platform_evaluation_runs
       SET status = 'RUNNING',
           started_at = coalesce(started_at, clock_timestamp()),
           lease_owner = p_worker_id,
           lease_epoch = lease_epoch + 1,
           lease_expires_at = clock_timestamp() + make_interval(secs => p_lease_seconds)
     WHERE evaluation_run_id = selected_run
       AND (status = 'QUEUED' OR (status = 'RUNNING' AND lease_expires_at <= clock_timestamp()))
     RETURNING evaluation_run_id, tenant_id, application_id, lease_epoch;
END;
$function$;

CREATE FUNCTION platform_renew_evaluation(p_run_id uuid, p_tenant_id varchar, p_application_id varchar,
                                          p_worker_id varchar, p_epoch bigint, p_lease_seconds integer)
RETURNS integer
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = pg_catalog, public
AS $function$
DECLARE changed integer;
BEGIN
    IF session_user <> 'platform_runtime' THEN
        RAISE EXCEPTION 'evaluation lease mutation is restricted to platform_runtime' USING ERRCODE = '42501';
    END IF;
    UPDATE public.platform_evaluation_runs
       SET lease_expires_at = clock_timestamp() + make_interval(secs => p_lease_seconds)
     WHERE evaluation_run_id = p_run_id
       AND tenant_id = p_tenant_id
       AND application_id = p_application_id
       AND status = 'RUNNING'
       AND lease_owner = p_worker_id
       AND lease_epoch = p_epoch
       AND lease_expires_at > clock_timestamp()
       AND deadline_at > clock_timestamp();
    GET DIAGNOSTICS changed = ROW_COUNT;
    RETURN changed;
END;
$function$;

DO $block$
DECLARE table_name text;
BEGIN
    FOREACH table_name IN ARRAY ARRAY['platform_evaluation_datasets', 'platform_evaluation_cases',
                                      'platform_evaluation_runs', 'platform_evaluation_results'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', table_name);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', table_name);
        EXECUTE format('CREATE POLICY %I ON %I USING (platform_tenant_context_matches(tenant_id, application_id)) WITH CHECK (platform_tenant_context_matches(tenant_id, application_id))', table_name || '_tenant_isolation', table_name);
        EXECUTE format('CREATE TRIGGER %I BEFORE INSERT OR UPDATE OR DELETE ON %I FOR EACH ROW EXECUTE FUNCTION platform_guard_current_scope()', table_name || '_require_tenant_scope', table_name);
    END LOOP;
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'platform_runtime') THEN
        GRANT SELECT, INSERT, UPDATE, DELETE ON platform_evaluation_datasets, platform_evaluation_cases,
            platform_evaluation_runs, platform_evaluation_results TO platform_runtime;
        GRANT EXECUTE ON FUNCTION platform_claim_evaluation(varchar, integer) TO platform_runtime;
        GRANT EXECUTE ON FUNCTION platform_renew_evaluation(uuid, varchar, varchar, varchar, bigint, integer) TO platform_runtime;
    END IF;
END;
$block$;
