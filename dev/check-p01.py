#!/usr/bin/env python3
"""Verify the P01 synthetic HTTP flow and print a sanitized replay fixture."""

import argparse
import json
import time
from urllib.error import HTTPError
from urllib.request import HTTPRedirectHandler, ProxyHandler, Request, build_opener
from uuid import UUID, uuid4


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=18081)
    args = parser.parse_args()
    require(1024 <= args.port <= 65535 and args.port != 8080, "Choose a P01 API port.")
    origin = f"http://127.0.0.1:{args.port}"
    opener = build_opener(ProxyHandler({}), NoRedirect())
    samples = {}

    def exchange(name, path, expected, payload=None, headers=None):
        data = None if payload is None else json.dumps(payload).encode("utf-8")
        request = Request(origin + path, data=data, headers=headers or {})
        try:
            response = opener.open(request, timeout=5)
        except HTTPError as error:
            response = error
        with response:
            require(response.status == expected, f"{name}: expected {expected}, got {response.status}")
            body = json.load(response)
            sample = {"method": request.get_method(), "path": path, "status": expected, "body": body}
            if payload is not None:
                sample["request"] = {"headers": headers, "body": payload}
            if response.headers.get("Location"):
                sample["headers"] = {"Location": response.headers["Location"]}
            samples[name] = sample
            return body

    app_a = "/api/v1/apps/product-a"
    app_b = "/api/v1/apps/product-b"
    capability = "/capabilities/text-generation/versions/1"
    catalog = exchange("catalog", app_a + "/capabilities", 200)
    contract = exchange("contract", app_a + capability, 200)
    require(contract in catalog, "Text generation v1 is missing from the catalog.")
    require(contract["capabilityId"] == "text-generation" and contract["version"] == 1,
            "Unexpected capability.")
    require(contract["inputSchema"]["properties"]["text"]["type"] == "string", "Unexpected input schema.")
    require(len(contract["contractHash"]) == 64, "Unexpected contract hash.")

    key = f"p01-{uuid4()}"
    headers = {"Content-Type": "application/json", "Idempotency-Key": key}
    payload = {"input": {"text": "为一笔订单生成简短确认语"}, "mode": "ASYNC"}
    submit = app_a + capability + "/runs"
    accepted = exchange("accepted", submit, 202, payload, headers)
    run_id = str(UUID(accepted["runId"]))
    location = f"{app_a}/runs/{run_id}"
    require(accepted["location"] == location and samples["accepted"]["headers"]["Location"] == location,
            "Incorrect Location on acceptance.")

    deadline = time.monotonic() + 20
    while True:
        result = exchange("terminal", location, 200)
        if result["status"] not in {"QUEUED", "RUNNING"}:
            break
        require(time.monotonic() < deadline, "Worker did not reach a terminal state.")
        time.sleep(0.25)

    retry = exchange("retry", submit, 202, payload, headers)
    require(retry["runId"] == run_id and retry["location"] == location, "Replay returned a different Run.")
    require(result["status"] == "SUCCEEDED" and result["outcome"] == "COMPLETE", "Generation failed.")
    require(result["runId"] == run_id and result["capabilityVersion"] == 1
            and result["bindingRevision"] >= 1 and result["contractHash"] == contract["contractHash"],
            "Wrong Run snapshot.")
    require(result["validation"]["valid"] and result["output"]["text"], "No validated output.")
    usage = result["usage"]
    require(usage["usageStatus"] == "ESTIMATED" and usage["costStatus"] == "UNKNOWN"
            and usage["providerAttempts"] == 1 and usage["calls"][0]["provider"] == "stub"
            and usage["inputTokens"] > 0 and usage["outputTokens"] > 0, "Unexpected stub usage.")

    changed = {"input": {"text": "为另一笔订单生成简短确认语"}, "mode": "ASYNC"}
    conflict = exchange("conflict", submit, 409, changed, headers)
    recent = exchange("recent", app_a + "/runs?limit=20", 200)
    require([row for row in recent if row["runId"] == run_id] == [result],
            "Expected one matching terminal Run in the recent list.")
    blocked = exchange("cross_app_detail", f"{app_b}/runs/{run_id}", 404)
    other_recent = exchange("cross_app_recent", app_b + "/runs?limit=20", 200)
    require(conflict["code"] == "IDEMPOTENCY_CONFLICT" and blocked["code"] == "RUN_NOT_FOUND",
            "Unexpected error codes.")
    require(all(row["runId"] != run_id for row in other_recent), "A Run leaked into B's recent list.")

    # A reused local server may already contain other runs. Publish only this synthetic sample.
    samples["recent"]["body"] = [row for row in recent if row["runId"] == run_id]
    samples["cross_app_recent"]["body"] = []
    for name, sample in samples.items():
        rows = sample["body"] if name == "recent" else [sample["body"]]
        for row in rows:
            if isinstance(row, dict):
                for field in ("traceId", "createdAt", "completedAt", "timestamp"):
                    if field in row:
                        row[field] = {
                            "traceId": "00000000000000000000000000000001",
                            "createdAt": "2026-01-01T00:00:00Z",
                            "completedAt": "2026-01-01T00:00:01Z",
                            "timestamp": "2026-01-01T00:00:02Z",
                        }[field]
    fixture = json.dumps(samples, ensure_ascii=False, indent=2)
    print(fixture.replace(run_id, "00000000-0000-4000-8000-000000000001").replace(key, "p01-demo-001"))


if __name__ == "__main__":
    main()
