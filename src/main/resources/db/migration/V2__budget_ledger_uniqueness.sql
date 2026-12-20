CREATE UNIQUE INDEX platform_budget_ledger_one_entry_type
    ON platform_budget_ledger (run_id, entry_type);

CREATE UNIQUE INDEX platform_budget_ledger_one_final_settlement
    ON platform_budget_ledger (run_id)
    WHERE entry_type IN ('SETTLEMENT', 'RELEASE');
