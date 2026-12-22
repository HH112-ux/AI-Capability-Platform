CREATE TABLE knowledge_upload_tasks (
    task_id             uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id           varchar(128) NOT NULL,
    application_id      varchar(128) NOT NULL,
    space_id            uuid NOT NULL REFERENCES knowledge_spaces(space_id),
    source_key          varchar(512) NOT NULL,
    title               varchar(1000) NOT NULL,
    restricted          boolean NOT NULL,
    input_object_id     uuid NOT NULL REFERENCES platform_objects(object_id),
    idempotency_key     varchar(256) NOT NULL,
    request_hash        char(64) NOT NULL,
    status              varchar(16) NOT NULL DEFAULT 'QUEUED',
    attempts            integer NOT NULL DEFAULT 0,
    maximum_attempts    integer NOT NULL DEFAULT 5,
    retryable           boolean NOT NULL DEFAULT false,
    available_at        timestamptz NOT NULL DEFAULT clock_timestamp(),
    lease_owner         varchar(256),
    lease_epoch         bigint NOT NULL DEFAULT 0,
    lease_expires_at    timestamptz,
    error_code          varchar(96),
    document_id         uuid,
    document_revision   integer,
    created_by          varchar(256) NOT NULL,
    created_at          timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at          timestamptz NOT NULL DEFAULT clock_timestamp(),
    completed_at        timestamptz,
    UNIQUE (tenant_id, application_id, space_id, created_by, idempotency_key),
    CHECK (status IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED')),
    CHECK (attempts >= 0 AND maximum_attempts BETWEEN 1 AND 20),
    CHECK ((status = 'RUNNING') = (lease_owner IS NOT NULL AND lease_expires_at IS NOT NULL)),
    CHECK ((status = 'SUCCEEDED') = (document_id IS NOT NULL AND document_revision IS NOT NULL AND completed_at IS NOT NULL)),
    CHECK (status <> 'CANCELLED' OR completed_at IS NOT NULL)
);

CREATE INDEX knowledge_upload_tasks_ready
    ON knowledge_upload_tasks (available_at, created_at, task_id)
    WHERE status IN ('QUEUED', 'RUNNING');
CREATE INDEX knowledge_upload_tasks_retained
    ON knowledge_upload_tasks (completed_at)
    WHERE status IN ('SUCCEEDED', 'FAILED', 'CANCELLED');

ALTER TABLE knowledge_upload_tasks ENABLE ROW LEVEL SECURITY;
ALTER TABLE knowledge_upload_tasks FORCE ROW LEVEL SECURITY;
CREATE POLICY knowledge_upload_tasks_scope ON knowledge_upload_tasks
    USING (platform_tenant_context_matches(tenant_id, application_id))
    WITH CHECK (platform_tenant_context_matches(tenant_id, application_id));

CREATE FUNCTION platform_renew_upload_task(
    p_task_id uuid, p_worker_id varchar, p_epoch bigint, p_lease_seconds integer)
RETURNS boolean
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = pg_catalog, public
AS $function$
DECLARE renewed boolean;
BEGIN
    IF session_user <> 'platform_runtime' THEN
        RAISE EXCEPTION 'ingestion lease renewal is restricted to platform_runtime' USING ERRCODE = '42501';
    END IF;
    IF p_lease_seconds < 10 OR p_lease_seconds > 600 THEN
        RAISE EXCEPTION 'ingestion lease is outside the supported range' USING ERRCODE = '22023';
    END IF;
    UPDATE knowledge_upload_tasks
       SET lease_expires_at = clock_timestamp() + make_interval(secs => p_lease_seconds),
           updated_at = clock_timestamp()
     WHERE task_id = p_task_id AND status = 'RUNNING' AND lease_owner = p_worker_id
       AND lease_epoch = p_epoch AND lease_expires_at > clock_timestamp();
    renewed := FOUND;
    RETURN renewed;
END;
$function$;

CREATE FUNCTION platform_claim_upload_task(
    p_worker_id varchar, p_lease_seconds integer, p_maximum_per_tenant integer)
RETURNS TABLE(task_id uuid, task_tenant varchar, task_application varchar, task_space_key varchar,
              task_source_key varchar, task_title varchar, task_restricted boolean,
              task_object uuid, task_created_by varchar, task_attempt integer,
              task_maximum_attempts integer, task_epoch bigint, task_lease_expires_at timestamptz)
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = pg_catalog, public
AS $function$
DECLARE
    candidate record;
    tried_tenants text[] := ARRAY[]::text[];
BEGIN
    IF session_user <> 'platform_runtime' THEN
        RAISE EXCEPTION 'ingestion claim is restricted to platform_runtime' USING ERRCODE = '42501';
    END IF;
    IF p_lease_seconds < 10 OR p_lease_seconds > 600 THEN
        RAISE EXCEPTION 'ingestion lease is outside the supported range' USING ERRCODE = '22023';
    END IF;
    IF p_maximum_per_tenant < 1 OR p_maximum_per_tenant > 1024 THEN
        RAISE EXCEPTION 'tenant concurrency limit is outside the supported range' USING ERRCODE = '22023';
    END IF;

    UPDATE knowledge_upload_tasks
       SET status = 'FAILED', retryable = true, error_code = 'UPLOAD_LEASE_EXHAUSTED',
           lease_owner = NULL, lease_expires_at = NULL, completed_at = clock_timestamp(),
           updated_at = clock_timestamp()
     WHERE status = 'RUNNING' AND lease_expires_at <= clock_timestamp()
       AND attempts >= maximum_attempts;

    FOR attempt_number IN 1..32 LOOP
        SELECT t.task_id, t.tenant_id
          INTO candidate
          FROM knowledge_upload_tasks t
         WHERE ((t.status = 'QUEUED' AND t.available_at <= clock_timestamp())
             OR (t.status = 'RUNNING' AND t.lease_expires_at <= clock_timestamp()
                 AND t.attempts < t.maximum_attempts))
           AND NOT (t.tenant_id = ANY (tried_tenants))
         ORDER BY t.available_at, t.created_at, t.task_id
         FOR UPDATE OF t SKIP LOCKED
         LIMIT 1;
        IF candidate.task_id IS NULL THEN
            RETURN;
        END IF;
        PERFORM pg_advisory_xact_lock(hashtextextended('upload-tenant:' || candidate.tenant_id, 0));
        IF (SELECT count(*) FROM knowledge_upload_tasks r
             WHERE r.tenant_id = candidate.tenant_id AND r.status = 'RUNNING'
               AND r.lease_expires_at > clock_timestamp()) < p_maximum_per_tenant THEN
            UPDATE knowledge_upload_tasks t
               SET status = 'RUNNING', lease_owner = p_worker_id,
                   lease_epoch = t.lease_epoch + 1,
                   lease_expires_at = clock_timestamp() + make_interval(secs => p_lease_seconds),
                   attempts = t.attempts + 1, error_code = NULL, updated_at = clock_timestamp()
             WHERE t.task_id = candidate.task_id
               AND ((t.status = 'QUEUED' AND t.available_at <= clock_timestamp())
                 OR (t.status = 'RUNNING' AND t.lease_expires_at <= clock_timestamp()
                     AND t.attempts < t.maximum_attempts));
            IF FOUND THEN
                RETURN QUERY
                SELECT t.task_id, t.tenant_id, t.application_id, s.space_key, t.source_key, t.title,
                       t.restricted, t.input_object_id, t.created_by, t.attempts, t.maximum_attempts,
                       t.lease_epoch, t.lease_expires_at
                  FROM knowledge_upload_tasks t
                  JOIN knowledge_spaces s ON s.space_id = t.space_id
                 WHERE t.task_id = candidate.task_id;
                RETURN;
            END IF;
        END IF;
        tried_tenants := array_append(tried_tenants, candidate.tenant_id);
    END LOOP;
END;
$function$;

CREATE FUNCTION platform_claim_upload_task(p_worker_id varchar, p_lease_seconds integer)
RETURNS TABLE(task_id uuid, task_tenant varchar, task_application varchar, task_space_key varchar,
              task_source_key varchar, task_title varchar, task_restricted boolean,
              task_object uuid, task_created_by varchar, task_attempt integer,
              task_maximum_attempts integer, task_epoch bigint, task_lease_expires_at timestamptz)
LANGUAGE sql SECURITY DEFINER
SET search_path = pg_catalog, public
AS $function$
    SELECT * FROM platform_claim_upload_task(p_worker_id, p_lease_seconds, 64);
$function$;

DO $block$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'platform_runtime') THEN
        REVOKE ALL ON knowledge_upload_tasks FROM platform_runtime;
        GRANT SELECT, INSERT, UPDATE ON knowledge_upload_tasks TO platform_runtime;
        REVOKE ALL ON FUNCTION platform_renew_upload_task(uuid, varchar, bigint, integer) FROM PUBLIC;
        GRANT EXECUTE ON FUNCTION platform_renew_upload_task(uuid, varchar, bigint, integer) TO platform_runtime;
        REVOKE ALL ON FUNCTION platform_claim_upload_task(varchar, integer, integer) FROM PUBLIC;
        GRANT EXECUTE ON FUNCTION platform_claim_upload_task(varchar, integer, integer) TO platform_runtime;
        REVOKE ALL ON FUNCTION platform_claim_upload_task(varchar, integer) FROM PUBLIC;
        GRANT EXECUTE ON FUNCTION platform_claim_upload_task(varchar, integer) TO platform_runtime;
    END IF;
END;
$block$;
