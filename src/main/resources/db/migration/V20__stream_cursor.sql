-- Null on historical runs and on tasks with no displayable output.
ALTER TABLE ai_runs ADD COLUMN last_delta_seq bigint
    CHECK (last_delta_seq > 0 AND last_delta_seq <= event_seq);
