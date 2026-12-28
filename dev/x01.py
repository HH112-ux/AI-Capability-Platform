"""Offline X01 acceptance against an empty cluster or the original V24 candidate."""
import argparse
from concurrent.futures import ThreadPoolExecutor
from hashlib import sha256
import json
from pathlib import Path
import signal
import socket
import sys
import tempfile
from uuid import UUID

import w02
from w02 import fixture, sql

APP = "/api/v1/apps/product-a/analytics"
QUERY = APP + "/queries"
CATALOG = APP + "/catalog"
COUNT = {"metric": "paid_orders"}
DAY1, DAY2, DAY3 = "2026-12-01", "2026-12-02", "2026-12-03"
SOURCE = dict(reference="synthetic://orders/v1", asOf="2026-12-04T00:00:00Z", firstDate=DAY1,
              lastDate=DAY3, timeZone="UTC", regions=["华东", "华北"])
# Independent labels: request, metric, window, region, expected scalar and matching orders.
CASES = [
    (dict(question="支付订单数是多少？"), "paid_orders", DAY1, DAY3, "全部", 4, 4),
    (dict(metric="paid_amount"), "paid_amount", DAY1, DAY3, "全部", 235, 4),
    (dict(question="2026-12-01至2026-12-02华东的实收金额是多少？"), "paid_amount", DAY1, DAY2, "华东", 200.01, 2),
    ({"metric": "paid_amount", "from": DAY1, "to": DAY2, "region": "华东", "maxSimulatedMicrounits": 12},
     "paid_amount", DAY1, DAY2, "华东", 200.01, 2),
    (dict(question="2026-12-01华北实收金额"), "paid_amount", DAY1, DAY1, "华北", 29.99, 1),
    (dict(question="2026-12-02华北的支付订单数"), "paid_orders", DAY2, DAY2, "华北", 0, 0),
    ({"metric": "paid_amount", "from": DAY3, "to": DAY3, "region": "华东"}, "paid_amount", DAY3, DAY3, "华东", 0, 0),
    (dict(COUNT, region="华北"), "paid_orders", DAY1, DAY3, "华北", 2, 2),
]
DAILY = (len(CASES) + 1) * 12
AUDIT = "from platform_audit_events where resource_type='ANALYTICS_QUERY'"
V24_SHA = "1fef43166dd936fe0fa0bfe23106f18ea5095fb34a59d9016ca0938857a8c2d8"


def free_port():
    with socket.socket() as sock:
        sock.bind((fixture.HOST, 0))
        return sock.getsockname()[1]


def check(sign):
    scope = "analytics.read analytics.revenue"
    full = sign(scope, subject="x01")
    reader = sign("analytics.read", subject="x01-reader")
    b = sign(scope, app="product-b")
    other = sign(scope, tenant=fixture.OTHER)

    def ask(body, status=200, token=full, code=None):
        return fixture.call(status, QUERY, token, "POST", body, code)

    fixture.call(401, CATALOG)
    catalog = fixture.call(200, CATALOG, full)
    assert catalog["source"] == SOURCE, catalog
    metrics = {m["id"]: m for m in catalog["metrics"]}
    assert set(metrics) == {"paid_orders", "paid_amount"}
    assert fixture.call(200, CATALOG, reader)["metrics"] == [metrics["paid_orders"]]
    for body, metric, start, end, region, value, matches in CASES:
        result = ask(body, token=reader if metric == "paid_orders" else full)
        assert result["value"] == value and result["source"] == SOURCE, result
        assert result["plan"] == {"metric": metric, "from": start, "to": end, "region": region, "status": "PAID"}
        m = result["metric"]
        assert m == metrics[metric] and m["version"] == 1 and "PAID" in m["definition"] and "全额退款" in m["definition"]
        assert m["unit"] == ("单" if metric == "paid_orders" else "CNY")
        assert result["usage"] == dict(rowsScanned=6, rowsMatched=matches, tokens=0,
                                       simulatedMicrounits=12, costStatus="UNKNOWN")
        query_id = UUID(result["queryId"])
        event = json.loads(sql(f"""select detail {AUDIT} and resource_id='{query_id}' and action='ANALYTICS_SUCCEEDED'
                               and tenant_id='{fixture.TENANT}' and application_id='product-a'"""))
        assert event == dict(plan=result["plan"], usage=result["usage"], version=1, source=SOURCE["reference"])
    print("PASS", len(CASES), "labels, definitions, provenance, usage and persisted receipts", query_id, flush=True)

    ask(COUNT, 403, b)
    ask(COUNT, 404, other, "DATASET_NOT_FOUND")
    fixture.call(404, CATALOG, other)
    fixture.call(404, QUERY.replace("product-a", "product-b"), b, "POST", COUNT)
    ask(COUNT, 403, sign("analytics.revenue"))
    blocked = sign(scope, subject="x01-revoked")
    fixture.call(200, CATALOG, blocked)
    fixture.call(200, "/api/v1/apps/product-a/admin/access/subjects/x01-revoked", sign("platform.access.manage"),
                 "PUT", dict(blocked=True, reason="synthetic revocation"))
    ask(COUNT, 403, blocked, "SUBJECT_ACCESS_REVOKED")
    fixture.call(403, CATALOG, blocked, code="SUBJECT_ACCESS_REVOKED")
    for body in [dict(metric="paid_amount"), dict(question="实收金额")]:
        ask(body, 404, reader, "METRIC_NOT_FOUND")
    ask(dict(metric="unknown"), 404, full, "METRIC_NOT_FOUND")
    invalid = [
        dict(question="支付订单数; DROP TABLE platform_tenants"),
        dict(question="UPDATE orders SET amount=0"), dict(question="删除订单后查支付订单数"),
        dict(COUNT, sql="DELETE FROM orders"), dict(COUNT, region="华东' OR '1'='1"),
        dict(metric="paid_orders UNION SELECT 1"), dict(question="支付订单数", **COUNT),
        dict(COUNT, tenantId=fixture.OTHER), dict(COUNT, groupBy="subject"), dict(COUNT, region="华南"),
        dict(COUNT, to=DAY1), {"metric": "paid_orders", "from": DAY2, "to": DAY1},
        {"metric": "paid_orders", "from": "+02026-12-01", "to": DAY2},
        dict(question="2026-12-04实收金额"), dict(COUNT, maxSimulatedMicrounits=-1),
        dict(COUNT, maxSimulatedMicrounits="12"), dict(question="支付订单数" + " " * 2048),
    ]
    for body in invalid:
        ask(body, 400, code="INVALID_QUERY")
    assert sql(f"select count(*) {AUDIT} and detail->>'reason'='INVALID_QUERY'") == str(len(invalid))
    assert sql(f"select count(*) {AUDIT} and detail->>'reason'='METRIC_NOT_FOUND'") == "3"
    assert sql(f"select count(*) {AUDIT} and tenant_id='{fixture.OTHER}' and action='ANALYTICS_DENIED'") == "1"
    print("PASS scoped catalog, same-name tenant, cross-app, revocation, unauthorized metrics and",
          len(invalid), "invalid inputs")

    ask(dict(COUNT, maxSimulatedMicrounits=11), 429, code="QUERY_BUDGET_EXCEEDED")
    for table, key, limit in [("platform_tenants", f"tenant_id='{fixture.TENANT}'", "current_budget_limit"),
                              ("platform_applications", f"tenant_id='{fixture.TENANT}' and application_id='product-a'",
                               "daily_budget_limit")]:
        sql(f"update {table} set reserved_budget={limit}-11 where {key}")
        ask(COUNT, 429, code="QUERY_BUDGET_EXCEEDED")
        sql(f"update {table} set reserved_budget=0 where {key}")
    with ThreadPoolExecutor(8) as pool:
        results = list(pool.map(lambda _: ask(COUNT, (200, 429)), range(12)))
    assert sum(item.get("value") == 4 for item in results) == 1
    assert sum(item.get("code") == "QUERY_BUDGET_EXCEEDED" for item in results) == 11
    ask(COUNT, 429, reader, "QUERY_BUDGET_EXCEEDED")
    assert sql(f"select count(*) {AUDIT} and detail->>'reason'='QUERY_BUDGET_EXCEEDED'") == "15"
    assert sql(f"select sum((detail #>> '{{usage,simulatedMicrounits}}')::int) {AUDIT}") == str(DAILY)
    assert sql(f"select count(*) {AUDIT} and action='ANALYTICS_DENIED' and detail ? 'usage'") == "0"
    assert sql(f"select count(*) {AUDIT} and (detail::text like '%DROP TABLE%' or detail ? 'question')") == "0"
    assert sql("select count(*) from platform_budget_ledger") == "0"
    print("PASS request, tenant, app and daily budget, 1/12 concurrent successes, total", DAILY)
    return [full, reader, b, other]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--upgrade", action="store_true")
    args = parser.parse_args()
    if not __debug__:
        raise RuntimeError("Assertions required")
    fixture.API_PORT, fixture.DB_PORT = free_port(), free_port()
    while fixture.DB_PORT == fixture.API_PORT:
        fixture.DB_PORT = free_port()
    with tempfile.TemporaryDirectory(prefix="x01-", dir="/tmp") as tmp:
        state = w02.state = Path(tmp)
        with fixture.database(state) as (env, seed), fixture.issuer() as (issuer, sign):
            if args.upgrade:
                baseline = fixture.ROOT / "target/x01/v24"
                jar = baseline / "target/ai-capability-platform-0.4.0-beta.3.jar"
                assert sha256(jar.read_bytes()).hexdigest() == V24_SHA
                with fixture.app(state, env, "jwt", issuer, jar=jar):
                    w02.verify_migrations(24)
                    w02.tokens.update(admin=sign("tools.manage tools.read", subject="w02-admin"))
                    w02.seed()
                    assert QUERY.replace("product-a", "{applicationId}") not in fixture.call(200, "/v3/api-docs")["paths"]
                    print("PASS original V24 JAR with two grants")
            env.update(PLATFORM_ANALYTICS_ENABLED="true", PLATFORM_ANALYTICS_DAILYLIMIT=str(DAILY))
            with fixture.app(state, env, "jwt", issuer):
                w02.verify_migrations(24)
                if args.upgrade:
                    assert sql("select count(*) from platform_workflow_tool_grants where enabled") == "2"
                seed()
                tokens = check(sign)
                log = (state / "api-jwt.log").read_text()
                assert not any(x in log for x in [*tokens, env["SPRING_DATASOURCE_PASSWORD"],
                                                   env["SPRING_FLYWAY_PASSWORD"], "Bearer ", "DROP TABLE", " ERROR "])
                assert "ERROR:" not in (state / "postgres.log").read_text()
    assert not state.exists()
    print("PASS cleanup and log checks")


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(1))
    main()
