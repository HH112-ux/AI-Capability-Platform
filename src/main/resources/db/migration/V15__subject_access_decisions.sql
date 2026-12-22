-- Append-only subject access decisions. A missing row or the latest row with
-- blocked = false permits current credentials issued after that decision.
CREATE TABLE platform_subject_access_decisions (
    decision_id    bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id      varchar(128) NOT NULL,
    application_id varchar(128) NOT NULL,
    subject_id     varchar(256) NOT NULL,
    blocked        boolean NOT NULL,
    reason         varchar(500) NOT NULL DEFAULT '',
    source         varchar(32) NOT NULL DEFAULT 'API',
    changed_by     varchar(256) NOT NULL,
    changed_at     timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id, application_id)
        REFERENCES platform_applications(tenant_id, application_id),
    CHECK (btrim(subject_id) <> '' AND subject_id = btrim(subject_id)),
    CHECK (source IN ('API', 'IDP'))
);

CREATE INDEX platform_subject_access_latest
    ON platform_subject_access_decisions
       (tenant_id, application_id, subject_id, decision_id DESC);

ALTER TABLE platform_subject_access_decisions ENABLE ROW LEVEL SECURITY;
ALTER TABLE platform_subject_access_decisions FORCE ROW LEVEL SECURITY;
CREATE POLICY platform_subject_access_scope ON platform_subject_access_decisions
    USING (platform_tenant_context_matches(tenant_id, application_id))
    WITH CHECK (platform_tenant_context_matches(tenant_id, application_id));
CREATE TRIGGER platform_subject_access_require_scope
    BEFORE INSERT OR UPDATE OR DELETE ON platform_subject_access_decisions
    FOR EACH ROW EXECUTE FUNCTION platform_guard_current_scope();

DO $block$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'platform_runtime') THEN
        REVOKE ALL ON platform_subject_access_decisions FROM platform_runtime;
        GRANT SELECT, INSERT ON platform_subject_access_decisions TO platform_runtime;
    END IF;
END;
$block$;
