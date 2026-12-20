CREATE FUNCTION platform_expire_evaluations()
RETURNS integer
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = pg_catalog, public
AS $function$
DECLARE changed integer;
BEGIN
    IF session_user <> 'platform_runtime' THEN
        RAISE EXCEPTION 'evaluation expiry is restricted to platform_runtime' USING ERRCODE = '42501';
    END IF;
    UPDATE public.platform_evaluation_runs
       SET status = 'TIMED_OUT',
           error_code = 'EVALUATION_TIMEOUT',
           error_message = 'The evaluation deadline expired before completion.',
           completed_at = clock_timestamp(),
           lease_owner = null,
           lease_expires_at = null
     WHERE status IN ('QUEUED', 'RUNNING')
       AND deadline_at <= clock_timestamp();
    GET DIAGNOSTICS changed = ROW_COUNT;
    RETURN changed;
END;
$function$;

GRANT EXECUTE ON FUNCTION platform_expire_evaluations() TO platform_runtime;
