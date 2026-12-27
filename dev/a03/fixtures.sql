-- Executed only in the newly created replay cluster, after the project's migrations.
BEGIN;
CREATE TEMP TABLE samples AS SELECT * FROM jsonb_to_recordset(:'samples'::jsonb)
    AS s(id uuid, ordinal integer, input jsonb, output jsonb);
INSERT INTO platform_evaluation_datasets
    (dataset_id, tenant_id, application_id, dataset_key, revision, case_count, created_by)
SELECT :'dataset', 'local-development-tenant', 'product-a', 'a02-synthetic-v1', 1, count(*), 'synthetic'
FROM samples;
INSERT INTO platform_evaluation_cases
    (case_id, dataset_id, tenant_id, application_id, ordinal, input_json, expected_output_json)
SELECT id, :'dataset', 'local-development-tenant', 'product-a', ordinal, input, '{}'::jsonb FROM samples;
-- R3 uses its seeded development release for result access. The imported exact gate is a fixture.
INSERT INTO platform_evaluation_runs
    (evaluation_run_id, dataset_id, tenant_id, application_id, capability_id, capability_version,
     binding_revision, contract_hash, status, total_cases, failed_cases, created_by, deadline_at, completed_at)
SELECT :'run', :'dataset', tenant_id, application_id, capability_id, version, binding_revision,
       contract_hash, 'SUCCEEDED', (SELECT count(*) FROM samples), (SELECT count(*) FROM samples),
       'synthetic', now(), now()
FROM application_capability_bindings WHERE tenant_id='local-development-tenant' AND application_id='product-a'
    AND capability_id='text-generation' AND version=1 AND binding_revision=1;
INSERT INTO platform_evaluation_results
    (evaluation_run_id, case_id, tenant_id, application_id, status, expected_output_json, outcome, output_json, error_code)
SELECT :'run', id, 'local-development-tenant', 'product-a', 'FAILED', '{}'::jsonb,
    CASE WHEN output IS NOT NULL THEN 'COMPLETE' END, output,
    CASE WHEN output IS NULL THEN 'OUTPUT_INVALID' END FROM samples;
COMMIT;
