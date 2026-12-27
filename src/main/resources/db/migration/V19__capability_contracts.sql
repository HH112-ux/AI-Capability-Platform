-- Existing plans were descriptive only. Never reinterpret them as executable instructions.
ALTER TABLE capability_releases
    DROP CONSTRAINT capability_releases_kind_check,
    ADD COLUMN contract_version integer NOT NULL DEFAULT 0,
    ADD CONSTRAINT valid_contract_version CHECK (contract_version >= 0);
ALTER TABLE capability_releases ALTER COLUMN contract_version SET DEFAULT 1;

-- Preserve delegated identity validity without storing bearer tokens.
ALTER TABLE ai_runs ADD COLUMN subject_issued_at timestamptz, ADD COLUMN subject_expires_at timestamptz;
ALTER TABLE platform_evaluation_runs ADD COLUMN subject_issued_at timestamptz, ADD COLUMN subject_expires_at timestamptz;
