ALTER TABLE application_capability_bindings
    DROP CONSTRAINT IF EXISTS application_capability_bindings_status_check;

ALTER TABLE application_capability_bindings
    ADD CONSTRAINT application_capability_bindings_status_check
    CHECK (status IN ('ACTIVE', 'CANDIDATE', 'SUPERSEDED', 'DISABLED'));

CREATE INDEX application_capability_candidates
    ON application_capability_bindings (tenant_id, application_id, capability_id, version, binding_revision)
    WHERE status = 'CANDIDATE';
