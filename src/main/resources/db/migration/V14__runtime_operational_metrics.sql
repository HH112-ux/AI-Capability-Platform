CREATE TABLE platform_worker_heartbeats (
    worker_id     varchar(180) PRIMARY KEY,
    worker_kind   varchar(24) NOT NULL,
    started_at    timestamptz NOT NULL DEFAULT clock_timestamp(),
    last_seen_at  timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK (worker_id <> '' AND worker_id = btrim(worker_id)),
    CHECK (worker_kind IN ('run', 'workflow', 'evaluation'))
);

CREATE INDEX platform_worker_heartbeats_kind_seen
    ON platform_worker_heartbeats (worker_kind, last_seen_at DESC);
CREATE INDEX platform_worker_heartbeats_last_seen
    ON platform_worker_heartbeats (last_seen_at);

CREATE FUNCTION platform_runtime_work_metrics()
RETURNS TABLE(work_kind varchar, work_state varchar, work_count bigint,
              oldest_age_seconds bigint, expired_leases bigint)
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = pg_catalog, public
AS $function$
DECLARE observed_at timestamptz := clock_timestamp();
BEGIN
    IF session_user NOT IN ('platform_runtime', 'platform_migrator', 'ai_platform_owner', 'postgres') THEN
        RAISE EXCEPTION 'runtime work metrics are restricted to trusted platform sessions'
            USING ERRCODE = '42501';
    END IF;

    RETURN QUERY
    WITH states(work_kind, work_state, ord) AS (
        VALUES
            ('run'::varchar, 'QUEUED'::varchar, 1),
            ('run'::varchar, 'RUNNING'::varchar, 2),
            ('workflow'::varchar, 'QUEUED'::varchar, 3),
            ('workflow'::varchar, 'RUNNING'::varchar, 4),
            ('workflow'::varchar, 'WAITING_APPROVAL'::varchar, 5),
            ('evaluation'::varchar, 'QUEUED'::varchar, 6),
            ('evaluation'::varchar, 'RUNNING'::varchar, 7)
    ),
    run_stats AS (
        SELECT 'run'::varchar AS work_kind,
               r.status::varchar AS work_state,
               count(*)::bigint AS work_count,
               min(r.created_at) AS oldest_created_at,
               count(*) FILTER (
                   WHERE r.status = 'RUNNING' AND r.lease_expires_at <= observed_at
               )::bigint AS expired_leases
          FROM public.ai_runs r
         WHERE r.status IN ('QUEUED', 'RUNNING')
         GROUP BY r.status
    ),
    workflow_stats AS (
        SELECT 'workflow'::varchar AS work_kind,
               r.status::varchar AS work_state,
               count(*)::bigint AS work_count,
               min(r.created_at) AS oldest_created_at,
               count(*) FILTER (
                   WHERE r.status = 'RUNNING' AND r.lease_expires_at <= observed_at
               )::bigint AS expired_leases
          FROM public.platform_workflow_runs r
         WHERE r.status IN ('QUEUED', 'RUNNING', 'WAITING_APPROVAL')
         GROUP BY r.status
    ),
    evaluation_stats AS (
        SELECT 'evaluation'::varchar AS work_kind,
               r.status::varchar AS work_state,
               count(*)::bigint AS work_count,
               min(r.created_at) AS oldest_created_at,
               count(*) FILTER (
                   WHERE r.status = 'RUNNING' AND r.lease_expires_at <= observed_at
               )::bigint AS expired_leases
          FROM public.platform_evaluation_runs r
         WHERE r.status IN ('QUEUED', 'RUNNING')
         GROUP BY r.status
    ),
    combined AS (
        SELECT * FROM run_stats
        UNION ALL
        SELECT * FROM workflow_stats
        UNION ALL
        SELECT * FROM evaluation_stats
    )
    SELECT s.work_kind,
           s.work_state,
           coalesce(c.work_count, 0)::bigint,
           CASE
               WHEN c.oldest_created_at IS NULL THEN 0::bigint
               ELSE floor(greatest(0::numeric,
                   extract(epoch FROM (observed_at - c.oldest_created_at))))::bigint
           END,
           coalesce(c.expired_leases, 0)::bigint
      FROM states s
      LEFT JOIN combined c
        ON c.work_kind = s.work_kind AND c.work_state = s.work_state
     ORDER BY s.ord;
END;
$function$;

CREATE FUNCTION platform_runtime_worker_metrics(p_stale_seconds integer)
RETURNS TABLE(worker_kind varchar, active_workers bigint,
              newest_heartbeat_age_seconds bigint)
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = pg_catalog, public
AS $function$
DECLARE observed_at timestamptz := clock_timestamp();
BEGIN
    IF session_user NOT IN ('platform_runtime', 'platform_migrator', 'ai_platform_owner', 'postgres') THEN
        RAISE EXCEPTION 'runtime worker metrics are restricted to trusted platform sessions'
            USING ERRCODE = '42501';
    END IF;
    IF p_stale_seconds IS NULL OR p_stale_seconds < 1 OR p_stale_seconds > 86400 THEN
        RAISE EXCEPTION 'stale threshold must be between 1 and 86400 seconds'
            USING ERRCODE = '22023';
    END IF;

    RETURN QUERY
    WITH kinds(worker_kind, ord) AS (
        VALUES
            ('run'::varchar, 1),
            ('workflow'::varchar, 2),
            ('evaluation'::varchar, 3)
    ),
    stats AS (
        SELECT h.worker_kind,
               count(*) FILTER (
                   WHERE h.last_seen_at >= observed_at - make_interval(secs => p_stale_seconds)
               )::bigint AS active_workers,
               max(h.last_seen_at) AS newest_heartbeat_at
          FROM public.platform_worker_heartbeats h
         GROUP BY h.worker_kind
    )
    SELECT k.worker_kind,
           coalesce(s.active_workers, 0)::bigint,
           CASE
               WHEN s.newest_heartbeat_at IS NULL THEN -1::bigint
               ELSE floor(greatest(0::numeric,
                   extract(epoch FROM (observed_at - s.newest_heartbeat_at))))::bigint
           END
      FROM kinds k
      LEFT JOIN stats s ON s.worker_kind = k.worker_kind
     ORDER BY k.ord;
END;
$function$;

REVOKE ALL ON TABLE platform_worker_heartbeats FROM PUBLIC;
REVOKE ALL ON FUNCTION platform_runtime_work_metrics() FROM PUBLIC;
REVOKE ALL ON FUNCTION platform_runtime_worker_metrics(integer) FROM PUBLIC;

DO $block$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'platform_runtime') THEN
        REVOKE ALL ON TABLE platform_worker_heartbeats FROM platform_runtime;
        GRANT SELECT, INSERT, UPDATE, DELETE ON platform_worker_heartbeats TO platform_runtime;
        GRANT EXECUTE ON FUNCTION platform_runtime_work_metrics() TO platform_runtime;
        GRANT EXECUTE ON FUNCTION platform_runtime_worker_metrics(integer) TO platform_runtime;
    END IF;
END;
$block$;
