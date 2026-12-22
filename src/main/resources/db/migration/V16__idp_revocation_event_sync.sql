-- Durable idempotency and ordering metadata for externally synchronized access
-- decisions. Local API decisions keep these columns null and remain append-only.
ALTER TABLE platform_subject_access_decisions
    ADD COLUMN event_id          varchar(256),
    ADD COLUMN source_sequence   bigint,
    ADD COLUMN event_fingerprint char(64),
    ADD COLUMN received_at       timestamptz NOT NULL DEFAULT clock_timestamp();

ALTER TABLE platform_subject_access_decisions
    ADD CONSTRAINT platform_subject_access_event_fields
        CHECK ((event_id IS NULL) = (event_fingerprint IS NULL)),
    ADD CONSTRAINT platform_subject_access_event_source
        CHECK (event_id IS NULL OR source = 'IDP'),
    ADD CONSTRAINT platform_subject_access_sequence_nonnegative
        CHECK (source_sequence IS NULL OR source_sequence >= 0);

CREATE UNIQUE INDEX platform_subject_access_idp_event
    ON platform_subject_access_decisions (tenant_id, application_id, event_id)
    WHERE event_id IS NOT NULL;

CREATE INDEX platform_subject_access_effective
    ON platform_subject_access_decisions
       (tenant_id, application_id, subject_id, changed_at DESC,
        source_sequence DESC NULLS LAST, decision_id DESC);
