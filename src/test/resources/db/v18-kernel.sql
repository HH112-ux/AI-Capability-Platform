-- Populated before V19 by the migration test. One historical result and an expired worker.
INSERT INTO ai_runs (run_id, tenant_id, application_id, capability_id, capability_version,
                     binding_revision, contract_hash, submitted_by, idempotency_key, request_hash,
                     input_json, mode, status, output_json, deadline_at, budget_reserved, trace_id,
                     lease_owner, lease_epoch, lease_expires_at)
SELECT gen_random_uuid(), tenant_id, application_id, capability_id, version, binding_revision,
       contract_hash, 'kernel-test', 'before-upgrade', repeat('a',64), '{"text":"legacy"}',
       'ASYNC', state, CASE WHEN state='SUCCEEDED' THEN '{"fields":{}}'::jsonb END,
       now() + interval '10 minutes', CASE WHEN state='RUNNING' THEN 4194848 ELSE 0 END,
       'old-trace', 'old-worker', 1, now() - interval '1 minute'
FROM application_capability_bindings
CROSS JOIN LATERAL (SELECT CASE WHEN capability_id='text-generation' THEN 'RUNNING' ELSE 'SUCCEEDED' END state) s
WHERE application_id='product-b';
INSERT INTO ai_work_items(run_id,tenant_id,application_id,status)
SELECT run_id,tenant_id,application_id,'CLAIMED' FROM ai_runs WHERE status='RUNNING';
INSERT INTO ai_run_steps(run_id,tenant_id,application_id,step_key,status)
SELECT run_id,tenant_id,application_id,'generate','RUNNING' FROM ai_work_items;
UPDATE platform_tenants SET reserved_budget=4194848;
UPDATE platform_applications SET reserved_budget=4194848 WHERE application_id='product-b';
UPDATE application_capability_bindings SET reserved_budget=4194848
WHERE application_id='product-b' AND capability_id='text-generation';
