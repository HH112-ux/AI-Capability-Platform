#!/usr/bin/env python3
"""Dashboard checks on the P02/P03 disposable loopback fixture."""

import argparse
from functools import partial
from importlib import import_module
import json
import os
from pathlib import Path
import socket
import tempfile
import time

p03 = import_module("check-p03")
fixture = p03.fixture
fixture.API_PORT, fixture.DB_PORT = 18096, 15496
call = fixture.call
OTHER = fixture.OTHER
PATH = "/api/v1/apps/product-a/admin/dashboard"
DAY = PATH + "?from=2026-12-25&to=2026-12-25"
READ = "platform.dashboard.read platform.applications.read"
MANAGE = "platform.dashboard.read platform.applications.manage"


def seed(sql):
    sql("""
        insert into ai_runs (tenant_id, application_id, capability_id, capability_version, binding_revision,
            contract_hash, submitted_by, idempotency_key, request_hash, input_json, mode, status, deadline_at,
            trace_id, budget_reserved, budget_currency, created_at, model_calls, usage_json)
        select tenant_id, application_id, capability_id, version, binding_revision, contract_hash,
            'hidden-subject', n::text, repeat('a',64), '{"text":"hidden-content"}', 'ASYNC',
            case n when 1 then 'SUCCEEDED' when 2 then 'FAILED' when 3 then 'QUEUED'
                when 4 then 'TIMED_OUT' when 5 then 'CANCELLED' when 6 then 'RUNNING' else 'SUCCEEDED' end,
            now(), 'hidden-trace', 1000, case when n = 3 then 'CNY' else 'USD' end,
            case n when 1 then '2026-12-25 00:00Z'::timestamptz when 2 then '2026-12-25 23:59:59.999999Z'
                when 3 then '2026-12-25 06:00Z' when 4 then '2026-12-26 00:00Z'
                when 5 then '2026-12-26 10:00Z' when 6 then '2026-12-26 11:00Z'
                else '2026-12-25 08:00Z' end,
            case n when 1 then '[{"modelVersion":"alpha","resource":"hidden-endpoint","number":1},
                                  {"modelVersion":"beta","number":2}]'::jsonb
                when 2 then '[{"modelVersion":"alpha"}]' when 4 then '[{"provider":"hidden-provider"}]' end,
            case n when 1 then '{"model":"hidden-id","providerAttempts":2,"providerRequestId":"hidden-request",
                "estimated":false,"inputTokens":20,"outputTokens":5,"pricingConfigured":true,
                "currency":"USD","costMicrounits":120}'::jsonb
                when 2 then '{"model":"alpha","providerAttempts":1,"estimated":true,"inputTokens":10,
                "outputTokens":0,"pricingConfigured":true,"currency":"USD","costMicrounits":0}'
                when 4 then '{"model":"beta","providerAttempts":1,"estimated":true,"usageStatus":"UNKNOWN",
                "inputTokens":0,"outputTokens":0,"pricingConfigured":true,"currency":"USD","costMicrounits":0}'
                when 5 then '{"model":"alpha","providerAttempts":1,"estimated":false,"inputTokens":0,
                "outputTokens":0,"pricingConfigured":false,"currency":"USD","costMicrounits":0}'
                when 6 then '{"model":"alpha","providerAttempts":1,"estimated":false,"inputTokens":9,
                "outputTokens":4,"pricingConfigured":true,"currency":"USD","costMicrounits":17}'
                else '{}' end
        from application_capability_bindings cross join generate_series(1,257) n
        where capability_id='text-generation' and version=1 and binding_revision=1
            and application_id = case when n <= 6 then 'product-b' else 'product-a' end;
        insert into ai_work_items (run_id,tenant_id,application_id) select run_id,tenant_id,application_id from ai_runs;
        insert into platform_budget_ledger (run_id,tenant_id,application_id,entry_type,amount)
            select run_id,tenant_id,application_id,'RESERVATION',1000 from ai_runs;
        insert into platform_budget_ledger (run_id,tenant_id,application_id,entry_type,amount)
            select run_id,tenant_id,application_id,case when idempotency_key='4' then 'RECONCILIATION' else 'SETTLEMENT' end,
                case idempotency_key when '1' then 120 when '4' then 1000 else 0 end
            from ai_runs where idempotency_key in ('1','2','4','5');
    """)


def check(token, sql):
    sql("revoke insert, update, delete on ai_runs, platform_budget_ledger from platform_runtime;")
    reader = token(READ)
    call(401, DAY)
    for scope in ("platform.dashboard.read", "platform.applications.manage", "platform.applications.read", "runs.read.all"):
        call(403, DAY, token(scope))
    call(403, DAY, token(READ, app="product-b"))
    call(404, DAY + "&targetApplicationId=other-only", reader)
    call(404, DAY + "&targetApplicationId=missing", reader)
    other = call(200, DAY, token(READ, tenant=OTHER))
    assert other["applicationIds"] == ["other-only", "product-a"] and other["totals"]["calls"] == 0
    assert not other["models"] and other["dispatches"] == other["retryAttempts"] == other["attributedCalls"] == 0
    assert len(call(200, PATH + "?from=2026-01-01&to=2026-04-03", reader)["daily"]) == 93
    for path in (PATH, PATH + "?from=2026-02-29&to=2026-03-01", PATH + "?from=2026-01-01&to=2026-04-04",
                 PATH + "?from=2026-12-26&to=2026-12-25", DAY + "&from=2026-12-25", DAY + "&tenantId=test",
                 DAY + "&targetApplicationId=", DAY + "&targetApplicationId=product-a&targetApplicationId=product-b"):
        call(400, path, reader)
    docs = (fixture.ROOT / "docs/dashboard-contract.md").read_text().split("```json")[1:]
    example, empty = [json.loads(block.split("```")[0]) for block in docs]
    selected = DAY + "&targetApplicationId=product-b"
    result = call(200, selected, reader)
    assert result == example, result
    assert call(200, selected, token(MANAGE)) == result
    full = call(200, DAY, reader)
    assert full["targetApplicationId"] is None and full["totals"]["calls"] == 254
    assert full["totals"]["successRate"] == 0.996047 and full["totals"]["unknownTokenRuns"] == 252
    assert full["runsWithoutSnapshot"] == 252 and full["dispatches"] == 3
    assert "hidden-" not in json.dumps(full)
    no_data = call(200, DAY.replace("12-25", "12-26") + "&targetApplicationId=product-a", reader)
    assert no_data["daily"] == [empty] and no_data["totals"]["successRate"] is None
    wide = call(200, PATH + "?from=2026-12-25&to=2026-12-27&targetApplicationId=product-b", reader)
    assert wide["daily"][0] == example["daily"][0] and wide["daily"][2] == dict(empty, date="2026-12-27")
    day = wide["daily"][1]
    assert (day["calls"], day["terminal"], day["successRate"], day["unknownTokenRuns"]) == (3, 2, 0, 1)
    assert day["costs"] == [dict(currency="USD", estimatedMicrounits="17", settledMicrounits=None, unknownRuns=2)]
    assert wide["totals"]["successRate"] == 0.25 and wide["totals"]["confirmed"]["inputTokens"] == 29
    assert wide["models"] == example["models"] and wide["attributedCalls"] == 2
    assert wide["dispatches"] == 4 and wide["retryAttempts"] == 1 and wide["runsWithoutSnapshot"] == 3
    billing = "/api/v1/apps/product-a/admin/apps/product-b/billing?from=2026-12-26&to=2026-12-26"
    accountant = token("platform.applications.read platform.billing.read")
    pending = call(200, billing, accountant)["currencies"][0]
    assert pending["pendingRuns"] == 1 and pending["reservedRuns"] == 1
    assert pending["outstandingMicrounits"] == "2000" and pending["settledMicrounits"] is None
    assert pending["unknownCostRuns"] == 2 and pending["estimatedMicrounits"] == "17"
    sql("""update ai_runs set model_calls = '[{"modelVersion":"first-only"},{"modelVersion":"beta"},
             {"modelVersion":"beta"}]' where idempotency_key = '4';""")
    retried = call(200, DAY.replace("12-25", "12-26") + "&targetApplicationId=product-b", reader)
    assert retried["models"] == [dict(model="beta", calls=1, dispatches=2, share=1)]
    assert retried["dispatches"] == 3 and retried["retryAttempts"] == 2 and retried["attributedCalls"] == 1
    sql("""
        update ai_runs set usage_json = '{"model":"beta","providerAttempts":1,"estimated":false,
            "inputTokens":0,"outputTokens":0,"pricingConfigured":true,"currency":"USD","costMicrounits":0}'
            where idempotency_key='4';
        insert into platform_budget_ledger (run_id,tenant_id,application_id,entry_type,amount)
            select run_id,tenant_id,application_id,'SETTLEMENT',0 from ai_runs where idempotency_key='4';
        update platform_applications set active=false where application_id='product-b';
    """)
    late = call(200, DAY.replace("12-25", "12-26") + "&targetApplicationId=product-b", reader)["totals"]
    assert late["costs"] == [dict(currency="USD", estimatedMicrounits="17", settledMicrounits="0", unknownRuns=1)]
    assert late["unknownTokenRuns"] == 0 and late["confirmed"]["runs"] == 3 and late["calls"] == 3
    reconciled = call(200, billing, accountant)
    assert not reconciled["budgets"]["active"]
    summary = reconciled["currencies"][0]
    assert summary["pendingRuns"] == 0 and summary["lateRuns"] == 1 and summary["settledRuns"] == 2
    assert summary["outstandingMicrounits"] == "1000" and summary["settledMicrounits"] == "0"
    sql("""
        update ai_runs set status='SUCCEEDED', usage_json = '{"model":"alpha","providerAttempts":1,
            "estimated":false,"inputTokens":1,"outputTokens":2,"pricingConfigured":true,
            "currency":"CNY","costMicrounits":9007199254740993}' where idempotency_key='3';
        insert into platform_budget_ledger (run_id,tenant_id,application_id,entry_type,amount)
            select run_id,tenant_id,application_id,'SETTLEMENT',9007199254740993 from ai_runs where idempotency_key='3';
    """)
    costs = call(200, selected, reader)["totals"]["costs"]
    assert costs == [dict(currency="CNY", estimatedMicrounits="9007199254740993",
                          settledMicrounits="9007199254740993", unknownRuns=0), example["totals"]["costs"][1]]
    call(403, DAY.replace("product-a", "product-b"), token(READ, app="product-b"))
    call(200, "/api/v1/apps/product-a/admin/access/subjects/synthetic-operator",
         token("platform.access.manage", subject="synthetic-admin"), "PUT", {"blocked": True, "reason": "Synthetic"})
    call(403, DAY, reader, code="SUBJECT_ACCESS_REVOKED")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serve", action="store_true", help="Keep a synthetic development fixture until Ctrl+C.")
    args = parser.parse_args()
    for port in (fixture.API_PORT, fixture.DB_PORT):
        with socket.socket() as sock:
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            sock.bind((fixture.HOST, port))
    with tempfile.TemporaryDirectory(prefix="platform-dashboard-", dir="/tmp") as directory:
        state = Path(directory)
        try:
            with fixture.database(state) as (db_env, seed_tenant):
                sql = partial(p03.fixture_sql, state)
                dev_env = dict(db_env, SPRING_APPLICATION_JSON=json.dumps({"platform": {"security": {
                    "development-applications": {"product-a": {"scopes": READ.split() + ["platform.billing.read"]}}
                }}}))
                if args.serve:
                    with fixture.app(state, dev_env, "development"):
                        seed(sql)
                        call(200, DAY)
                        print(f"Dashboard fixture ready at http://{fixture.HOST}:{fixture.API_PORT}{DAY}", flush=True)
                        try:
                            while True:
                                time.sleep(1)
                        except KeyboardInterrupt:
                            return
                with fixture.issuer() as (url, token), fixture.app(state, db_env, "jwt", url):
                    seed_tenant()
                    seed(sql)
                    check(token, sql)
                    snapshot = call(200, "/v3/api-docs")
                    if os.environ.get("PLATFORM_UPDATE_OPENAPI") == "1":
                        (fixture.ROOT / "target/dashboard-openapi.json").write_text(json.dumps(snapshot))
                    else:
                        assert snapshot == json.loads((fixture.ROOT / "docs/openapi/platform-v1.json").read_text())
                with fixture.app(state, dev_env, "development"):
                    call(200, DAY)
                    call(403, DAY.replace("product-a", "product-b"))
                    sql("update platform_applications set active=false where application_id='product-a';")
                    call(403, DAY, code="APPLICATION_INACTIVE")
        except Exception:
            for log in state.glob("*.log"):
                lines = log.read_text().splitlines()
                failures = [line for line in lines if "Exception" in line or "ERROR" in line or "FATAL" in line]
                print(f"{log.name} (failure summary):")
                print("\n".join((failures or lines)[-4:]))
            raise
    print("Dashboard passed: JWT, development guard, tenant/application isolation, contract examples, "
          "257 runs, UTC dates, dispatches, tokens, ledger and late receipt.")


if __name__ == "__main__":
    main()
