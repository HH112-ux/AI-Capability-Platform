CREATE TABLE platform_tool_proposals (
    proposal_id     uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       varchar(128) NOT NULL,
    application_id  varchar(128) NOT NULL,
    tool_id         uuid NOT NULL,
    requested_by    varchar(256) NOT NULL,
    idempotency_key varchar(256) NOT NULL,
    request_hash    char(64) NOT NULL,
    target          varchar(500) NOT NULL,
    input_json      jsonb NOT NULL,
    created_at      timestamptz NOT NULL DEFAULT statement_timestamp(),
    expires_at      timestamptz NOT NULL,
    decision        varchar(16),
    decided_by      varchar(256),
    decided_at      timestamptz,
    FOREIGN KEY (tool_id, tenant_id, application_id)
        REFERENCES platform_tools(tool_id, tenant_id, application_id),
    UNIQUE (tenant_id, application_id, tool_id, requested_by, idempotency_key),
    CHECK (expires_at > created_at AND expires_at <= created_at + interval '24 hours'),
    CHECK (decision IN ('APPROVED', 'REJECTED')),
    CHECK (num_nonnulls(decision, decided_by, decided_at) IN (0, 3)),
    CHECK (decided_at IS NULL OR (decided_at >= created_at AND decided_at < expires_at))
);

CREATE INDEX platform_tool_proposals_pending
    ON platform_tool_proposals (tenant_id, application_id, expires_at, proposal_id)
    WHERE decision IS NULL;

CREATE FUNCTION platform_guard_tool_decision() RETURNS trigger
LANGUAGE plpgsql AS $function$
BEGIN
    IF OLD.decision IS NOT NULL OR NEW.decision IS NULL THEN
        RAISE EXCEPTION 'tool proposal decisions are final' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$function$;

CREATE TRIGGER platform_tool_proposals_final_decision
    BEFORE UPDATE ON platform_tool_proposals
    FOR EACH ROW EXECUTE FUNCTION platform_guard_tool_decision();

ALTER TABLE platform_tool_proposals ENABLE ROW LEVEL SECURITY;
ALTER TABLE platform_tool_proposals FORCE ROW LEVEL SECURITY;
CREATE POLICY platform_tool_proposals_scope ON platform_tool_proposals
    USING (platform_tenant_context_matches(tenant_id, application_id))
    WITH CHECK (platform_tenant_context_matches(tenant_id, application_id));
CREATE TRIGGER platform_tool_proposals_require_tenant_scope
    BEFORE INSERT OR UPDATE OR DELETE ON platform_tool_proposals
    FOR EACH ROW EXECUTE FUNCTION platform_guard_current_scope();

DO $block$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'platform_runtime') THEN
        -- V1 grants table-wide DML by default. Only the decision fields may change after creation.
        REVOKE ALL ON platform_tool_proposals FROM platform_runtime;
        GRANT SELECT, INSERT (tenant_id, application_id, tool_id, requested_by, idempotency_key,
                              request_hash, target, input_json, expires_at),
              UPDATE (decision, decided_by, decided_at)
            ON platform_tool_proposals TO platform_runtime;
    END IF;
END;
$block$;
