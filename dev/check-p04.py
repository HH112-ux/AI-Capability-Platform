#!/usr/bin/env python3
"""P04 isolated HTTP replay. Uses only a temporary cluster and synthetic worker receipts."""

from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
from importlib import import_module
import json
import os
from pathlib import Path
import secrets
import socket
import subprocess
import tempfile
from urllib.error import HTTPError
from urllib.request import Request
from zoneinfo import ZoneInfo

p03 = import_module("check-p03")
fixture = p03.fixture
fixture.API_PORT, fixture.DB_PORT = 18094, 15494
ROOT = fixture.ROOT
APP = "/api/v1/apps/product-a"
BASE = APP + "/admin/apps/product-a/billing"
SUBMIT = APP + "/capabilities/text-generation/versions/1/runs"
READ = "platform.applications.read platform.billing.read"
DAY = datetime.now(timezone.utc).date().isoformat()
PERIOD = f"?from={DAY}&to={DAY}"
REPORT = BASE + PERIOD


def get(status, path, token=None):
    result = fixture.call(status, path, token)
    if status == 200:
        text = json.dumps(result)
        for field in ("hidden-", "systemPrompt", "submittedBy", "providerRequestId", "deployment", "detail",
                      "idempotencyKey", "usage_json", "inputJson", "outputJson", "traceId", "actor"):
            assert field not in text, field
    return result


def submit(token, key, status=202, text="hidden-synthetic-input"):
    request = Request(f"http://{fixture.HOST}:{fixture.API_PORT}{SUBMIT}",
                      json.dumps({"input": {"text": text}, "mode": "ASYNC"}).encode(),
                      {"Content-Type": "application/json", "Idempotency-Key": key, "Authorization": "Bearer " + token})
    try:
        response = fixture.HTTP.open(request, timeout=8)
    except HTTPError as error:
        response = error
    with response:
        assert response.status == status, response.status
        body = json.load(response)
        if status == 429:
            assert body["code"] == "QUOTA_EXCEEDED"
        return body.get("runId")


def worker(state, db, first, second):
    env = {"PATH": os.environ["PATH"], **db}
    java = Path(os.environ["JAVA_HOME"]) / "bin/java"
    jar = ROOT / "target/ai-capability-platform-0.4.0-beta.4.jar"
    with (state / "worker.log").open("w") as log:
        subprocess.run([java, "-Dloader.main=io.github.hh112ux.platform.runtime.BillingReceiptFixture",
                        "-Dloader.path=" + str(ROOT / "target/test-classes"), "-cp", jar,
                        "org.springframework.boot.loader.launch.PropertiesLauncher", first, second],
                       cwd=state, env=env, stdout=log, stderr=log, check=True, timeout=45)


def check(state, db, token):
    reader = token(READ)
    user = token("runs.create runs.read", subject="hidden-user")
    other = token(READ, tenant=fixture.OTHER)

    def sql(statement):
        p03.fixture_sql(state, statement)

    def report():
        return get(200, REPORT, reader)

    def ledger(run):
        return get(200, BASE + "/runs/" + run, reader)

    get(401, REPORT)
    for scope in ("platform.applications.manage", "platform.billing.read", "platform.catalog.manage",
                  "platform.applications.read platform.dashboard.read", "runs.read.all"):
        get(403, REPORT, token(scope))
    get(403, REPORT, token(READ, app="product-b"))
    get(404, REPORT.replace("/apps/product-a/billing", "/apps/other-only/billing"), reader)
    get(400, REPORT + "&tenantId=other", reader)
    get(400, BASE + "?from=2026-01-01&to=2026-12-31", reader)
    assert report()["currencies"] == []
    assert get(200, REPORT, token("platform.billing.read platform.applications.manage")) == report()
    key = secrets.token_hex(16)
    with ThreadPoolExecutor(max_workers=2) as pool:
        one, replay = list(pool.map(lambda _: submit(user, key), range(2)))
    assert one == replay
    submit(user, key, 409, "changed")
    detail = ledger(one)
    assert detail["state"] == "RESERVED" and detail["estimatedMicrounits"] is None
    assert [e["type"] for e in detail["entries"]] == ["RESERVATION"]
    amount = int(detail["entries"][0]["amountMicrounits"])
    assert amount > 0
    current = report()
    assert current["currencies"][0]["runs"] == 1 and current["currencies"][0]["reservedRuns"] == 1
    assert current["currencies"][0]["outstandingMicrounits"] == str(amount)
    assert current["currencies"][0]["settledMicrounits"] is None
    assert get(200, REPORT, other)["currencies"] == []
    route = BASE + "/runs/" + one
    get(404, route, other)
    get(404, route.replace("/apps/product-a/billing", "/apps/product-b/billing"), reader)
    get(403, route, user)
    get(400, route + "?tenantId=other", reader)
    # All following writes are confined to the disposable seeded cluster.
    tenant = "platform_tenants set current_budget_limit"
    app = "platform_applications set daily_budget_limit"
    binding = "application_capability_bindings set "
    target = " and application_id='product-a'"
    text = target + " and capability_id='text-generation'"
    for field, where, cap in ((tenant, "", amount), (app, target, amount),
                              (binding + "daily_budget_limit", text, amount),
                              (binding + "budget_limit", text, amount - 1)):
        def limit(value):
            sql(f"update {field}={value} where tenant_id='{fixture.TENANT}'{where};")

        limit(cap)
        before = report()
        assert before["currencies"][0]["runs"] == 1
        submit(user, secrets.token_hex(16), 429)
        assert report() == before
        limit(10000000000 if field == tenant else 100000000)

    fixture.call(200, APP + "/runs/" + one, user, "DELETE")
    released = ledger(one)
    assert released["state"] == "RELEASED" and released["costStatus"] == "UNKNOWN"
    assert [e["type"] for e in released["entries"]] == ["RESERVATION", "RELEASE"]
    assert [int(e["amountMicrounits"]) for e in released["entries"]] == [amount, amount]
    assert report()["budgets"]["application"]["reservedMicrounits"] == "0"
    sql(f"update {app}={amount} where tenant_id='{fixture.TENANT}'{target};")
    first = submit(user, secrets.token_hex(16))
    assert report()["budgets"]["application"]["remainingMicrounits"] == "0"
    sql(f"update {app}=100000000 where tenant_id='{fixture.TENANT}'{target};")
    second = submit(user, secrets.token_hex(16))
    worker(state, db, first, second)
    for run, expected, amount_due, types in [
            (first, "SETTLED", "40", ["RESERVATION", "SETTLEMENT"]),
            (second, "LATE_SETTLED", "125", ["RESERVATION", "RECONCILIATION", "SETTLEMENT"])]:
        line = ledger(run)
        assert line["state"] == expected and line["estimatedMicrounits"] == amount_due
        assert line["costStatus"] == "ESTIMATED" and line["bindingRevision"] == 1
        assert [entry["type"] for entry in line["entries"]] == types
        assert line["entries"][-1]["amountMicrounits"] == amount_due
        assert all(e["amountMicrounits"] == str(amount) for e in line["entries"][:-1])
    assert ledger(second)["status"] == "FAILED"
    final = report()
    assert final["currencies"] == [dict(currency="USD", runs=3, reservedRuns=0, releasedRuns=1,
        pendingRuns=0, settledRuns=2, lateRuns=1, inconsistentRuns=0, unknownCostRuns=1,
        reservedMicrounits=str(amount * 3), releasedMicrounits=str(amount), outstandingMicrounits="0",
        estimatedMicrounits="165", settledMicrounits="165")], final
    budgets = final["budgets"]
    active = next(b for b in budgets["bindings"] if b["capabilityId"] == "text-generation")
    assert active["bindingRevision"] == 1 and active["perRunLimitMicrounits"] == "100000000"
    for balance in (budgets["application"], budgets["tenant"], active["daily"]):
        assert balance["spentMicrounits"] == "165" and balance["reservedMicrounits"] == "0"
        assert int(balance["remainingMicrounits"]) == int(balance["limitMicrounits"]) - 165
    assert budgets["asOf"] == datetime.now(ZoneInfo(budgets["timeZone"])).date().isoformat()
    assert budgets["currencyConsistent"]
    dashboard = get(200, APP + "/admin/dashboard" + PERIOD, token("platform.dashboard.read platform.applications.read"))
    assert dashboard["totals"]["costs"][0]["settledMicrounits"] == "165"
    assert dashboard["totals"]["calls"] == 3 and dashboard["totals"]["successRate"] == 0.333333
    sql("update platform_applications set daily_budget_date=current_date-2 where application_id='product-a';")
    assert report()["budgets"]["application"]["spentMicrounits"] == "0"
    sql(f"update ai_runs set budget_currency='CNY' where run_id='{first}';")
    mixed = report()
    assert not mixed["budgets"]["currencyConsistent"]
    assert mixed["budgets"]["tenant"]["remainingMicrounits"] is None
    assert [c["currency"] for c in mixed["currencies"]] == ["CNY", "USD"]
    assert mixed["currencies"][0]["settledMicrounits"] is None
    assert ledger(first)["entries"][-1]["amountMicrounits"] is None
    sql(f"update platform_budget_ledger set amount=126 where run_id='{second}' and entry_type='SETTLEMENT';")
    assert ledger(second)["state"] == "INCONSISTENT"
    assert report()["currencies"][1]["outstandingMicrounits"] is None
    fixture.call(200, APP + "/admin/access/subjects/synthetic-operator",
                 token("platform.access.manage", subject="synthetic-admin"), "PUT",
                 {"blocked": True, "reason": "Synthetic"})
    get(403, REPORT, reader)
    get(403, route, reader)
    print(f"P04 PASS: reservation {amount}, 4 quota denials, release {amount}, settlement 40, "
          "late settlement 125 once, outstanding 0, mixed currency, mismatch and access controls.")


def main():
    for port in (fixture.API_PORT, fixture.DB_PORT):
        with socket.socket() as sock:
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            sock.bind((fixture.HOST, port))
    with tempfile.TemporaryDirectory(prefix="platform-p04-", dir="/tmp") as folder:
        state = Path(folder)
        try:
            with fixture.database(state) as (db, seed), fixture.issuer() as (url, token), fixture.app(state, db, "jwt", url):
                seed()
                check(state, db, token)
                assert fixture.call(200, "/v3/api-docs") == json.loads((ROOT / "docs/openapi/platform-v1.json").read_text())
        except Exception:
            for log in state.glob("*.log"):
                errors = [line for line in log.read_text().splitlines()
                          if "Exception" in line or "ERROR" in line or "AssertionError" in line]
                print("\n".join(errors[-4:]))
            raise


if __name__ == "__main__":
    main()
