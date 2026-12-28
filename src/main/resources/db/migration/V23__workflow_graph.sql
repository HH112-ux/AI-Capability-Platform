ALTER TABLE platform_workflows ADD COLUMN graph jsonb CHECK (jsonb_typeof(graph) = 'object');
ALTER TABLE platform_workflow_runs ADD COLUMN node_states jsonb NOT NULL DEFAULT '{}'
    CHECK (jsonb_typeof(node_states) = 'object');
