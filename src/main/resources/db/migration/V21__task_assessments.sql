-- Empty for pre-R3 records. Never reconstruct a past deployment from current routing.
ALTER TABLE ai_runs ADD COLUMN model_calls jsonb;
ALTER TABLE platform_evaluation_cases ADD COLUMN quality_rules jsonb;
ALTER TABLE platform_evaluation_results
    ADD COLUMN assessment jsonb,
    ADD COLUMN usage_json jsonb,
    ADD COLUMN review jsonb;
ALTER TABLE platform_evaluation_runs ADD COLUMN pending_usage jsonb;
