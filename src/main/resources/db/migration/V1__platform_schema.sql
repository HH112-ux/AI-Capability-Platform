CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE TABLE platform_tenants (
    tenant_id            varchar(128) PRIMARY KEY,
    display_name         varchar(200) NOT NULL,
    active               boolean NOT NULL DEFAULT true,
    created_at           timestamptz NOT NULL DEFAULT clock_timestamp()
);

ALTER TABLE platform_tenants
    ADD COLUMN current_budget_limit bigint NOT NULL DEFAULT 10000000000 CHECK (current_budget_limit > 0),
    ADD COLUMN current_budget_spent bigint NOT NULL DEFAULT 0 CHECK (current_budget_spent >= 0),
    ADD COLUMN reserved_budget bigint NOT NULL DEFAULT 0 CHECK (reserved_budget >= 0);

CREATE TABLE platform_applications (
    tenant_id            varchar(128) NOT NULL REFERENCES platform_tenants(tenant_id),
    application_id       varchar(128) NOT NULL,
    display_name         varchar(200) NOT NULL,
    active               boolean NOT NULL DEFAULT true,
    daily_budget_limit   bigint NOT NULL DEFAULT 100000000,
    daily_budget_spent   bigint NOT NULL DEFAULT 0,
    daily_budget_date    date NOT NULL DEFAULT current_date,
    reserved_budget      bigint NOT NULL DEFAULT 0,
    created_at           timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (tenant_id, application_id),
    CHECK (daily_budget_limit > 0),
    CHECK (daily_budget_spent >= 0)
);
ALTER TABLE platform_applications ADD CONSTRAINT platform_applications_reserved_budget_nonnegative CHECK (reserved_budget >= 0);

CREATE TABLE capability_releases (
    tenant_id            varchar(128) NOT NULL REFERENCES platform_tenants(tenant_id),
    capability_id        varchar(128) NOT NULL,
    version              integer NOT NULL,
    name                 varchar(200) NOT NULL,
    kind                 varchar(40) NOT NULL,
    status               varchar(24) NOT NULL DEFAULT 'PUBLISHED',
    input_schema         jsonb NOT NULL,
    output_schema        jsonb NOT NULL,
    execution_plan       jsonb NOT NULL,
    content_hash         char(64) NOT NULL,
    release_description text NOT NULL DEFAULT '',
    published_by         varchar(256) NOT NULL,
    released_at          timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (tenant_id, capability_id, version),
    UNIQUE (tenant_id, capability_id, content_hash),
    CHECK (kind IN ('TEXT_GENERATION', 'STRUCTURED_EXTRACTION')),
    CHECK (version > 0)
);

CREATE TABLE application_capability_bindings (
    tenant_id            varchar(128) NOT NULL,
    application_id       varchar(128) NOT NULL,
    capability_id        varchar(128) NOT NULL,
    version              integer NOT NULL,
    binding_revision     bigint NOT NULL,
    status               varchar(24) NOT NULL,
    text_model           varchar(160) NOT NULL,
    extraction_model     varchar(160) NOT NULL,
    system_prompt        text NOT NULL,
    maximum_output_tokens integer NOT NULL,
    budget_limit         bigint NOT NULL,
    daily_budget_limit   bigint NOT NULL,
    daily_budget_spent   bigint NOT NULL DEFAULT 0,
    daily_budget_date    date NOT NULL DEFAULT current_date,
    reserved_budget      bigint NOT NULL DEFAULT 0,
    timeout_seconds      integer NOT NULL,
    contract_hash        char(64) NOT NULL,
    revision             integer NOT NULL,
    activated_at         timestamptz NOT NULL DEFAULT clock_timestamp(),
    activated_by         varchar(256) NOT NULL,
    updated_by           varchar(256) NOT NULL,
    updated_at           timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id, application_id)
        REFERENCES platform_applications(tenant_id, application_id),
    FOREIGN KEY (tenant_id, capability_id, version)
        REFERENCES capability_releases(tenant_id, capability_id, version),
    PRIMARY KEY (tenant_id, application_id, capability_id, version, binding_revision),
    CHECK (status IN ('ACTIVE', 'SUPERSEDED', 'DISABLED')),
    CHECK (maximum_output_tokens BETWEEN 32 AND 8192),
    CHECK (budget_limit > 0 AND daily_budget_limit > 0),
    CHECK (daily_budget_spent >= 0 AND reserved_budget >= 0),
    CHECK (timeout_seconds BETWEEN 5 AND 300),
    CHECK (revision > 0)
);

CREATE UNIQUE INDEX application_capability_one_active
    ON application_capability_bindings (tenant_id, application_id, capability_id)
    WHERE status = 'ACTIVE';

CREATE TABLE ai_runs (
    run_id                uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id             varchar(128) NOT NULL,
    application_id        varchar(128) NOT NULL,
    capability_id         varchar(128) NOT NULL,
    capability_version    integer NOT NULL,
    binding_revision      bigint NOT NULL,
    contract_hash         char(64) NOT NULL,
    submitted_by          varchar(256) NOT NULL,
    idempotency_key       varchar(256) NOT NULL,
    request_hash          char(64) NOT NULL,
    input_json            jsonb NOT NULL,
    mode                  varchar(16) NOT NULL,
    status                varchar(32) NOT NULL DEFAULT 'QUEUED',
    outcome               varchar(48),
    output_json           jsonb,
    validation_json       jsonb,
    error_code            varchar(96),
    error_message         varchar(2000),
    usage_json            jsonb NOT NULL DEFAULT '{}'::jsonb,
    effects_json          jsonb NOT NULL DEFAULT '{}'::jsonb,
    progress_message      varchar(240),
    progress_percent      smallint NOT NULL DEFAULT 0,
    deadline_at           timestamptz NOT NULL,
    lease_owner           varchar(160),
    lease_epoch           bigint NOT NULL DEFAULT 0,
    lease_expires_at      timestamptz,
    cancel_requested_at   timestamptz,
    started_at            timestamptz,
    completed_at          timestamptz,
    event_seq             bigint NOT NULL DEFAULT 0,
    actual_cost           bigint NOT NULL DEFAULT 0,
    estimated_cost        boolean NOT NULL DEFAULT false,
    budget_reserved       bigint NOT NULL,
    budget_currency       char(3) NOT NULL DEFAULT 'USD',
    trace_id              varchar(96) NOT NULL,
    retained_until        timestamptz,
    created_at            timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at            timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id, application_id)
        REFERENCES platform_applications(tenant_id, application_id),
    FOREIGN KEY (tenant_id, capability_id, capability_version)
        REFERENCES capability_releases(tenant_id, capability_id, version),
    FOREIGN KEY (tenant_id, application_id, capability_id, capability_version, binding_revision)
        REFERENCES application_capability_bindings(tenant_id, application_id, capability_id, version, binding_revision),
    UNIQUE (tenant_id, application_id, capability_id, capability_version, submitted_by, idempotency_key),
    UNIQUE (tenant_id, application_id, run_id),
    CHECK (mode IN ('SYNC', 'ASYNC')),
    CHECK (status IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED', 'TIMED_OUT')),
    CHECK (progress_percent BETWEEN 0 AND 100),
    CHECK (lease_epoch >= 0 AND actual_cost >= 0 AND budget_reserved >= 0)
);

CREATE INDEX ai_runs_tenant_application_recent
    ON ai_runs (tenant_id, application_id, created_at DESC);
CREATE INDEX ai_runs_expired_leases
    ON ai_runs (lease_expires_at)
    WHERE status = 'RUNNING';
CREATE INDEX ai_runs_expired_queued
    ON ai_runs (deadline_at, created_at)
    WHERE status = 'QUEUED';

CREATE TABLE ai_work_items (
    run_id             uuid PRIMARY KEY REFERENCES ai_runs(run_id) ON DELETE CASCADE,
    tenant_id          varchar(128) NOT NULL,
    application_id     varchar(128) NOT NULL,
    status             varchar(16) NOT NULL DEFAULT 'READY',
    available_at       timestamptz NOT NULL DEFAULT clock_timestamp(),
    created_at         timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK (status IN ('READY', 'CLAIMED', 'DONE')),
    UNIQUE (run_id, tenant_id, application_id)
);
CREATE UNIQUE INDEX ai_runs_run_tenant_application ON ai_runs(run_id, tenant_id, application_id);
ALTER TABLE ai_work_items ADD CONSTRAINT ai_work_items_run_scope_fk
    FOREIGN KEY (run_id, tenant_id, application_id) REFERENCES ai_runs(run_id, tenant_id, application_id);
CREATE INDEX ai_work_items_ready ON ai_work_items (available_at, created_at, run_id) WHERE status = 'READY';

CREATE FUNCTION platform_rls_bypass_guard()
RETURNS boolean
LANGUAGE sql STABLE
AS $function$
    SELECT session_user IN ('ai_platform_owner', 'platform_migrator', 'postgres')
        OR current_user IN ('ai_platform_owner', 'platform_migrator', 'postgres')
$function$;

CREATE FUNCTION platform_tenant_context_matches(row_tenant varchar, row_application varchar)
RETURNS boolean
LANGUAGE sql STABLE
AS $function$
    SELECT platform_rls_bypass_guard()
        OR (current_setting('app.tenant_id', true) IS NOT NULL
            AND current_setting('app.tenant_id', true) <> ''
            AND row_tenant = current_setting('app.tenant_id', true)
            AND (current_setting('app.application_id', true) IS NOT NULL
                 OR (session_user = 'platform_runtime' AND row_application IS NOT NULL))
            AND (row_application IS NULL OR current_setting('app.application_id', true) = '*'
                 OR row_application = current_setting('app.application_id', true)))
$function$;

CREATE FUNCTION platform_claim_work(p_worker_id varchar, p_lease_seconds integer)
RETURNS TABLE(claimed_run_id uuid, claimed_tenant_id varchar, claimed_application_id varchar, claimed_epoch bigint)
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = pg_catalog, public
AS $function$
DECLARE selected_run uuid;
BEGIN
    SELECT w.run_id INTO selected_run FROM public.ai_work_items w
    JOIN public.ai_runs r ON r.run_id = w.run_id
    WHERE ((w.status = 'READY' AND w.available_at <= clock_timestamp() AND r.status = 'QUEUED')
       OR (w.status = 'CLAIMED' AND r.status = 'RUNNING' AND r.lease_expires_at <= clock_timestamp()))
      AND r.deadline_at > clock_timestamp()
      AND r.cancel_requested_at IS NULL
      AND NOT EXISTS (SELECT 1 FROM public.ai_run_attempts a WHERE a.run_id = r.run_id AND a.status IN ('SUBMITTED', 'SUCCEEDED'))
    ORDER BY w.available_at, w.created_at, w.run_id
    FOR UPDATE OF w, r SKIP LOCKED LIMIT 1;
    IF selected_run IS NULL THEN RETURN; END IF;
    RETURN QUERY UPDATE public.ai_runs SET status = 'RUNNING',
        started_at = coalesce(started_at, clock_timestamp()), lease_owner = p_worker_id,
        lease_epoch = lease_epoch + 1, lease_expires_at = clock_timestamp() + make_interval(secs => p_lease_seconds),
        progress_message = 'Preparing capability execution', updated_at = clock_timestamp()
    WHERE run_id = selected_run AND status IN ('QUEUED', 'RUNNING')
    RETURNING run_id, tenant_id, application_id, lease_epoch;
    UPDATE public.ai_work_items SET status = 'CLAIMED' WHERE run_id = selected_run;
END;
$function$;

CREATE FUNCTION platform_worker_update(p_run_id uuid, p_tenant_id varchar, p_application_id varchar,
                                       p_worker_id varchar, p_epoch bigint, p_action varchar,
                                       p_message varchar, p_percent smallint, p_lease_seconds integer)
RETURNS integer
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = pg_catalog, public
AS $function$
DECLARE changed integer := 0;
BEGIN
    IF session_user <> 'platform_runtime' THEN
        RAISE EXCEPTION 'worker lease mutation is restricted to platform_runtime' USING ERRCODE = '42501';
    END IF;
    IF p_action = 'RENEW' THEN
        UPDATE public.ai_runs SET lease_expires_at = clock_timestamp() + make_interval(secs => p_lease_seconds),
            updated_at = clock_timestamp()
        WHERE run_id = p_run_id AND tenant_id = p_tenant_id AND application_id = p_application_id
          AND status = 'RUNNING' AND lease_owner = p_worker_id AND lease_epoch = p_epoch
          AND lease_expires_at > clock_timestamp() AND deadline_at > clock_timestamp()
          AND cancel_requested_at IS NULL;
        GET DIAGNOSTICS changed = ROW_COUNT;
    ELSIF p_action = 'PROGRESS' THEN
        UPDATE public.ai_runs SET progress_message = left(p_message, 240), progress_percent = p_percent,
            updated_at = clock_timestamp()
        WHERE run_id = p_run_id AND tenant_id = p_tenant_id AND application_id = p_application_id
          AND status = 'RUNNING' AND lease_owner = p_worker_id AND lease_epoch = p_epoch
          AND lease_expires_at > clock_timestamp() AND deadline_at > clock_timestamp()
          AND cancel_requested_at IS NULL AND p_percent BETWEEN 0 AND 100;
        GET DIAGNOSTICS changed = ROW_COUNT;
    ELSIF p_action = 'PREPARE_CALL' THEN
        UPDATE public.ai_runs SET updated_at = clock_timestamp()
        WHERE run_id = p_run_id AND tenant_id = p_tenant_id AND application_id = p_application_id
          AND status = 'RUNNING' AND lease_owner = p_worker_id AND lease_epoch = p_epoch
          AND lease_expires_at > clock_timestamp() AND deadline_at > clock_timestamp()
          AND cancel_requested_at IS NULL;
        GET DIAGNOSTICS changed = ROW_COUNT;
    END IF;
    RETURN changed;
END;
$function$;

CREATE FUNCTION platform_find_expired_runs(p_limit integer)
RETURNS TABLE(found_run_id uuid, found_tenant_id varchar, found_application_id varchar,
              found_capability_id varchar, found_capability_version integer, found_binding_revision bigint,
              found_reservation bigint, found_status varchar, found_cancel_requested boolean, found_has_pending_attempt boolean)
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = pg_catalog, public
AS $function$
BEGIN
    IF session_user <> 'platform_runtime' THEN
        RAISE EXCEPTION 'run housekeeping is restricted to platform_runtime' USING ERRCODE = '42501';
    END IF;
    RETURN QUERY
    SELECT r.run_id, r.tenant_id, r.application_id, r.capability_id, r.capability_version,
           r.binding_revision, r.budget_reserved, r.status, r.cancel_requested_at IS NOT NULL,
           EXISTS (SELECT 1 FROM public.ai_run_attempts a WHERE a.run_id = r.run_id AND a.status = 'SUBMITTED')
    FROM public.ai_runs r
    WHERE (r.status = 'QUEUED' AND (r.deadline_at <= clock_timestamp() OR r.cancel_requested_at IS NOT NULL))
       OR (r.status = 'RUNNING' AND (r.deadline_at <= clock_timestamp()
           OR r.cancel_requested_at IS NOT NULL
           OR (r.lease_expires_at <= clock_timestamp() AND EXISTS
               (SELECT 1 FROM public.ai_run_attempts a WHERE a.run_id = r.run_id AND a.status IN ('SUBMITTED', 'SUCCEEDED')))))
    ORDER BY r.created_at, r.run_id
    FOR UPDATE OF r SKIP LOCKED
    LIMIT greatest(1, least(p_limit, 500));
END;
$function$;

CREATE TABLE ai_run_steps (
    run_id               uuid NOT NULL REFERENCES ai_runs(run_id) ON DELETE CASCADE,
    tenant_id            varchar(128) NOT NULL,
    application_id       varchar(128) NOT NULL,
    step_key             varchar(96) NOT NULL,
    status               varchar(32) NOT NULL,
    attempt_number       integer NOT NULL DEFAULT 0,
    input_hash           char(64),
    output_json          jsonb,
    updated_at           timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (run_id, tenant_id, application_id) REFERENCES ai_work_items(run_id, tenant_id, application_id),
    PRIMARY KEY (run_id, step_key),
    CHECK (attempt_number >= 0)
);

CREATE TABLE ai_run_attempts (
    attempt_id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    run_id               uuid NOT NULL REFERENCES ai_runs(run_id) ON DELETE CASCADE,
    tenant_id            varchar(128) NOT NULL,
    application_id       varchar(128) NOT NULL,
    step_key             varchar(96) NOT NULL,
    attempt_number       integer NOT NULL,
    lease_epoch          bigint NOT NULL,
    model_id             varchar(160),
    provider_request_id  varchar(256),
    status               varchar(32) NOT NULL,
    error_code           varchar(96),
    input_tokens         bigint,
    output_tokens        bigint,
    actual_cost          bigint,
    estimated_cost       boolean NOT NULL DEFAULT false,
    started_at           timestamptz NOT NULL DEFAULT clock_timestamp(),
    completed_at         timestamptz,
    FOREIGN KEY (run_id, tenant_id, application_id) REFERENCES ai_work_items(run_id, tenant_id, application_id),
    FOREIGN KEY (run_id, step_key) REFERENCES ai_run_steps(run_id, step_key),
    UNIQUE (run_id, step_key, attempt_number),
    CHECK (input_tokens IS NULL OR input_tokens >= 0),
    CHECK (output_tokens IS NULL OR output_tokens >= 0),
    CHECK (actual_cost IS NULL OR actual_cost >= 0)
);

CREATE TABLE ai_run_events (
    run_id               uuid NOT NULL REFERENCES ai_runs(run_id) ON DELETE CASCADE,
    tenant_id            varchar(128) NOT NULL,
    application_id       varchar(128) NOT NULL,
    seq                  bigint NOT NULL,
    event_type           varchar(48) NOT NULL,
    payload              jsonb NOT NULL,
    created_at           timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (run_id, tenant_id, application_id) REFERENCES ai_work_items(run_id, tenant_id, application_id),
    PRIMARY KEY (run_id, seq),
    CHECK (seq > 0)
);

CREATE TABLE platform_budget_ledger (
    ledger_id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    run_id               uuid NOT NULL REFERENCES ai_runs(run_id),
    application_id       varchar(128) NOT NULL,
    tenant_id            varchar(128) NOT NULL,
    entry_type           varchar(24) NOT NULL,
    amount               bigint NOT NULL,
    estimated            boolean NOT NULL DEFAULT false,
    detail               jsonb NOT NULL DEFAULT '{}'::jsonb,
    created_at           timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id, application_id) REFERENCES platform_applications(tenant_id, application_id),
    FOREIGN KEY (run_id, tenant_id, application_id) REFERENCES ai_work_items(run_id, tenant_id, application_id),
    UNIQUE (run_id, entry_type),
    CHECK (amount >= 0),
    CHECK (entry_type IN ('RESERVATION', 'SETTLEMENT', 'RELEASE', 'RECONCILIATION'))
);

CREATE TABLE platform_audit_events (
    audit_id             bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id            varchar(128) NOT NULL,
    application_id       varchar(128),
    actor                varchar(256) NOT NULL,
    action               varchar(96) NOT NULL,
    resource_type        varchar(96) NOT NULL,
    resource_id          varchar(256) NOT NULL,
    detail               jsonb NOT NULL DEFAULT '{}'::jsonb,
    created_at           timestamptz NOT NULL DEFAULT clock_timestamp()
);

CREATE TABLE platform_outbox (
    outbox_id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id            varchar(128) NOT NULL,
    application_id       varchar(128) NOT NULL,
    aggregate_id         varchar(128) NOT NULL,
    event_type           varchar(96) NOT NULL,
    payload              jsonb NOT NULL,
    available_at         timestamptz NOT NULL DEFAULT clock_timestamp(),
    delivered_at         timestamptz,
    delivery_attempts    integer NOT NULL DEFAULT 0,
    created_at           timestamptz NOT NULL DEFAULT clock_timestamp()
);

CREATE INDEX platform_outbox_ready ON platform_outbox (available_at, created_at) WHERE delivered_at IS NULL;

CREATE FUNCTION platform_guard_current_tenant()
RETURNS trigger
LANGUAGE plpgsql
AS $function$
DECLARE
    active_tenant varchar(128) := current_setting('app.tenant_id', true);
BEGIN
    IF current_user IN ('ai_platform_owner', 'postgres', 'platform_migrator') THEN
        IF TG_OP = 'DELETE' THEN
            RETURN OLD;
        END IF;
        RETURN NEW;
    END IF;
    IF active_tenant IS NULL OR active_tenant = '' THEN
        RAISE EXCEPTION 'tenant scope is required' USING ERRCODE = '42501';
    END IF;
    IF TG_OP <> 'INSERT' AND OLD.tenant_id <> active_tenant THEN
        RAISE EXCEPTION 'cross-tenant mutation rejected' USING ERRCODE = '42501';
    END IF;
    IF TG_OP <> 'DELETE' AND NEW.tenant_id <> active_tenant THEN
        RAISE EXCEPTION 'cross-tenant mutation rejected' USING ERRCODE = '42501';
    END IF;
    IF TG_OP = 'DELETE' THEN
        RETURN OLD;
    END IF;
    RETURN NEW;
END;
$function$;

CREATE FUNCTION platform_guard_current_scope()
RETURNS trigger
LANGUAGE plpgsql
AS $function$
DECLARE active_tenant varchar(128) := current_setting('app.tenant_id', true);
DECLARE active_application varchar(128) := current_setting('app.application_id', true);
BEGIN
    IF platform_rls_bypass_guard() THEN
        IF TG_OP = 'DELETE' THEN RETURN OLD; END IF;
        RETURN NEW;
    END IF;
    IF active_tenant IS NULL OR active_tenant = '' OR active_application IS NULL OR active_application = '' THEN
        RAISE EXCEPTION 'tenant and application scope are required' USING ERRCODE = '42501';
    END IF;
    IF TG_OP <> 'INSERT' AND (OLD.tenant_id <> active_tenant OR (active_application <> '*' AND OLD.application_id IS DISTINCT FROM active_application)) THEN
        RAISE EXCEPTION 'cross-application mutation rejected' USING ERRCODE = '42501';
    END IF;
    IF TG_OP <> 'DELETE' AND (NEW.tenant_id <> active_tenant OR (active_application <> '*' AND NEW.application_id IS DISTINCT FROM active_application)) THEN
        RAISE EXCEPTION 'cross-application mutation rejected' USING ERRCODE = '42501';
    END IF;
    IF TG_OP = 'DELETE' THEN RETURN OLD; END IF;
    RETURN NEW;
END;
$function$;

CREATE FUNCTION platform_claim_tenant_work(p_worker_id varchar, p_lease_seconds integer)
RETURNS TABLE(claimed_run_id uuid, claimed_tenant_id varchar, claimed_application_id varchar, claimed_epoch bigint)
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = pg_catalog, public
AS $function$
BEGIN
    IF session_user <> 'platform_runtime' THEN
        RAISE EXCEPTION 'worker claim is restricted to platform_runtime' USING ERRCODE = '42501';
    END IF;
    RETURN QUERY SELECT c.claimed_run_id, c.claimed_tenant_id, c.claimed_application_id, c.claimed_epoch
        FROM public.platform_claim_work(p_worker_id, p_lease_seconds) c;
END;
$function$;

DO $block$
DECLARE table_name text;
BEGIN
    ALTER TABLE platform_tenants ENABLE ROW LEVEL SECURITY;
    ALTER TABLE platform_tenants FORCE ROW LEVEL SECURITY;
    CREATE POLICY platform_tenants_tenant_isolation ON platform_tenants
        USING (platform_rls_bypass_guard() OR tenant_id = current_setting('app.tenant_id', true))
        WITH CHECK (platform_rls_bypass_guard() OR tenant_id = current_setting('app.tenant_id', true));
    CREATE TRIGGER platform_tenants_tenant_scope BEFORE INSERT OR UPDATE OR DELETE ON platform_tenants
        FOR EACH ROW EXECUTE FUNCTION platform_guard_current_tenant();
    ALTER TABLE platform_tenants ENABLE ROW LEVEL SECURITY;
    ALTER TABLE platform_tenants FORCE ROW LEVEL SECURITY;

    FOREACH table_name IN ARRAY ARRAY['platform_applications', 'application_capability_bindings', 'ai_runs', 'platform_budget_ledger', 'ai_work_items', 'platform_audit_events', 'platform_outbox', 'ai_run_events', 'ai_run_steps', 'ai_run_attempts'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', table_name);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', table_name);
        EXECUTE format('CREATE POLICY %I ON %I USING (platform_tenant_context_matches(tenant_id, application_id)) WITH CHECK (platform_tenant_context_matches(tenant_id, application_id))', table_name || '_tenant_isolation', table_name);
        EXECUTE format('CREATE TRIGGER %I BEFORE INSERT OR UPDATE OR DELETE ON %I FOR EACH ROW EXECUTE FUNCTION platform_guard_current_scope()', table_name || '_require_tenant_scope', table_name);
    END LOOP;
    ALTER TABLE platform_tenants ENABLE ROW LEVEL SECURITY;
    ALTER TABLE platform_tenants FORCE ROW LEVEL SECURITY;
    ALTER TABLE capability_releases ENABLE ROW LEVEL SECURITY;
    ALTER TABLE capability_releases FORCE ROW LEVEL SECURITY;
    CREATE POLICY capability_releases_tenant_isolation ON capability_releases
        USING (platform_rls_bypass_guard() OR tenant_id = current_setting('app.tenant_id', true))
        WITH CHECK (platform_rls_bypass_guard() OR tenant_id = current_setting('app.tenant_id', true));
    CREATE TRIGGER capability_releases_tenant_scope BEFORE INSERT OR UPDATE OR DELETE ON capability_releases
        FOR EACH ROW EXECUTE FUNCTION platform_guard_current_tenant();
END;
$block$;

DO $block$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'platform_runtime') THEN
        GRANT CONNECT ON DATABASE ai_platform TO platform_runtime;
        GRANT USAGE ON SCHEMA public TO platform_runtime;
        GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO platform_runtime;
        REVOKE DELETE ON ai_work_items FROM platform_runtime;
        REVOKE ALL ON flyway_schema_history FROM platform_runtime;
        GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO platform_runtime;
        REVOKE ALL ON FUNCTION platform_claim_work(varchar, integer) FROM PUBLIC;
        REVOKE ALL ON FUNCTION platform_claim_work(varchar, integer) FROM platform_runtime;
        REVOKE ALL ON FUNCTION platform_claim_tenant_work(varchar, integer) FROM PUBLIC;
        GRANT SELECT, UPDATE ON ai_work_items TO platform_migrator;
        GRANT EXECUTE ON FUNCTION platform_claim_tenant_work(varchar, integer) TO platform_runtime;
        REVOKE ALL ON FUNCTION platform_find_expired_runs(integer) FROM PUBLIC;
        GRANT EXECUTE ON FUNCTION platform_find_expired_runs(integer) TO platform_runtime;
        REVOKE ALL ON FUNCTION platform_worker_update(uuid, varchar, varchar, varchar, bigint, varchar, varchar, smallint, integer) FROM PUBLIC;
        GRANT EXECUTE ON FUNCTION platform_worker_update(uuid, varchar, varchar, varchar, bigint, varchar, varchar, smallint, integer) TO platform_runtime;
        REVOKE TRUNCATE, REFERENCES, TRIGGER ON ALL TABLES IN SCHEMA public FROM platform_runtime;
        REVOKE CREATE ON SCHEMA public FROM platform_runtime;
        ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO platform_runtime;
        ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT USAGE, SELECT ON SEQUENCES TO platform_runtime;
    END IF;
END;
$block$;

INSERT INTO platform_tenants (tenant_id, display_name) VALUES ('local-development-tenant', 'Local development tenant');
INSERT INTO platform_applications (tenant_id, application_id, display_name)
VALUES ('local-development-tenant', 'product-a', 'Development product A'),
       ('local-development-tenant', 'product-b', 'Development product B');
ALTER TABLE platform_applications ALTER COLUMN daily_budget_limit SET DEFAULT 100000000;

DO $block$
DECLARE app_id text;
DECLARE extraction_input jsonb;
DECLARE extraction_output jsonb;
DECLARE generation_output jsonb;
DECLARE generation_plan jsonb;
DECLARE extraction_plan jsonb;
DECLARE input_text text;
DECLARE output_text text;
DECLARE plan_text text;
DECLARE content_hash text;
BEGIN
    input_text := '{"$schema":"https://json-schema.org/draft/2020-12/schema","type":"object","required":["text"],"additionalProperties":false,"properties":{"text":{"type":"string","minLength":1,"maxLength":48000}}}';
    generation_output := '{"$schema":"https://json-schema.org/draft/2020-12/schema","type":"object","required":["text"],"additionalProperties":false,"properties":{"text":{"type":"string","minLength":1,"maxLength":120000}}}'::jsonb;
    extraction_input := '{"$schema":"https://json-schema.org/draft/2020-12/schema","type":"object","required":["text","fields"],"additionalProperties":false,"properties":{"text":{"type":"string","minLength":1,"maxLength":48000},"fields":{"type":"array","minItems":1,"maxItems":50,"items":{"type":"object","required":["name","description","type"],"additionalProperties":false,"properties":{"name":{"type":"string","pattern":"^[A-Za-z][A-Za-z0-9_]{0,63}$"},"description":{"type":"string","minLength":1,"maxLength":500},"type":{"enum":["string","number","integer","boolean"]},"required":{"type":"boolean"},"enum":{"type":"array","maxItems":50,"items":{"type":"string","maxLength":500}}}}}}}'::jsonb;
    extraction_output := '{"$schema":"https://json-schema.org/draft/2020-12/schema","type":"object","required":["fields","validation"],"additionalProperties":false,"properties":{"fields":{"type":"object"},"validation":{"type":"object","required":["valid","errors"],"properties":{"valid":{"type":"boolean"},"errors":{"type":"array","items":{"type":"string"}}}}}}'::jsonb;
    generation_plan := '{"executor":"prompt-completion","executorVersion":1,"step":"generate","resources":["model.chat","prompt.system"],"outputValidation":"schema-2020-12","stream":true,"maximumAttempts":1,"maximumOutputTokens":2048,"effects":"none"}'::jsonb;
    extraction_plan := '{"executor":"structured-extraction","executorVersion":1,"steps":[{"id":"extract","resources":["model.structured","prompt.system"],"maximumAttempts":1},{"id":"validate","executor":"json-schema-2020-12"},{"id":"locate-evidence","executor":"source-text-offsets"}],"effects":"none"}'::jsonb;

    plan_text := '{"capabilityId":"text-generation","kind":"TEXT_GENERATION","inputSchema":' || input_text || ',"outputSchema":' || generation_output::text || ',"plan":' || generation_plan::text || '}';
    content_hash := encode(digest(plan_text, 'sha256'), 'hex');
    INSERT INTO capability_releases (tenant_id, capability_id, version, name, kind, input_schema, output_schema, execution_plan, content_hash, release_description, published_by)
    VALUES ('local-development-tenant', 'text-generation', 1, 'Text generation', 'TEXT_GENERATION', input_text::jsonb, generation_output, generation_plan, content_hash, 'Shared version for text generation.', 'platform-bootstrap');
    FOR app_id IN SELECT value FROM jsonb_array_elements_text('["product-a","product-b"]'::jsonb) LOOP
        plan_text := '{"releaseHash":"' || content_hash || '","textModel":"local-deterministic","extractionModel":"local-deterministic","systemPrompt":"Provide a concise and accurate response to the user''s request.","maximumOutputTokens":2048,"budgetLimit":100000000,"dailyBudgetLimit":100000000,"timeoutSeconds":90}';
        INSERT INTO application_capability_bindings (tenant_id, application_id, capability_id, version, binding_revision, status, text_model, extraction_model, system_prompt, maximum_output_tokens, budget_limit, daily_budget_limit, timeout_seconds, contract_hash, revision, activated_by, updated_by)
        VALUES ('local-development-tenant', app_id, 'text-generation', 1, 1, 'ACTIVE', 'local-deterministic', 'local-deterministic', 'Provide a concise and accurate response to the user''s request.', 2048, 100000000, 100000000, 90, encode(digest(plan_text, 'sha256'), 'hex'), 1, 'platform-bootstrap', 'platform-bootstrap');
    END LOOP;

    output_text := '{"capabilityId":"structured-extraction","kind":"STRUCTURED_EXTRACTION","inputSchema":' || extraction_input::text || ',"outputSchema":' || extraction_output::text || ',"plan":' || extraction_plan::text || '}';
    content_hash := encode(digest(output_text, 'sha256'), 'hex');
    INSERT INTO capability_releases (tenant_id, capability_id, version, name, kind, input_schema, output_schema, execution_plan, content_hash, release_description, published_by)
    VALUES ('local-development-tenant', 'structured-extraction', 1, 'Structured extraction', 'STRUCTURED_EXTRACTION', extraction_input, extraction_output, extraction_plan, content_hash, 'Type-safe field extraction with explicit evidence and validation.', 'platform-bootstrap');
    FOR app_id IN SELECT value FROM jsonb_array_elements_text('["product-a","product-b"]'::jsonb) LOOP
        plan_text := '{"releaseHash":"' || content_hash || '","textModel":"local-deterministic","extractionModel":"local-deterministic","systemPrompt":"Extract only values supported by the source text. Use null when a field is not present.","maximumOutputTokens":2048,"budgetLimit":100000000,"dailyBudgetLimit":100000000,"timeoutSeconds":90}';
        INSERT INTO application_capability_bindings (tenant_id, application_id, capability_id, version, binding_revision, status, text_model, extraction_model, system_prompt, maximum_output_tokens, budget_limit, daily_budget_limit, timeout_seconds, contract_hash, revision, activated_by, updated_by)
        VALUES ('local-development-tenant', app_id, 'structured-extraction', 1, 1, 'ACTIVE', 'local-deterministic', 'local-deterministic', 'Extract only values supported by the source text. Use null when a field is not present.', 2048, 100000000, 100000000, 90, encode(digest(plan_text, 'sha256'), 'hex'), 1, 'platform-bootstrap', 'platform-bootstrap');
    END LOOP;
END;
$block$;

INSERT INTO platform_audit_events (tenant_id, application_id, actor, action, resource_type, resource_id, detail)
VALUES ('local-development-tenant', NULL, 'platform-bootstrap', 'INITIAL_CAPABILITIES_PUBLISHED', 'PLATFORM', 'bootstrap',
        '{"sharedApplications":["product-a","product-b"],"capabilityVersions":["text-generation@1","structured-extraction@1"]}'::jsonb);
