#!/usr/bin/env python3
"""Read existing R3 evaluations and associated product Runs. Never submit model input."""
import argparse
from collections import Counter
from datetime import datetime
import importlib.util
import json
from pathlib import Path
import re
import uuid

spec = importlib.util.spec_from_file_location("readiness", Path(__file__).with_name("check-model-readiness.py"))
api = importlib.util.module_from_spec(spec)
spec.loader.exec_module(api)


def summarize(evaluation, rows, runs, source, billing=(None, {})):
    currency, charges = billing
    if evaluation["status"] in {"QUEUED", "RUNNING"}:
        raise ValueError("Evaluation is still running.")
    if len({row["caseId"] for row in rows}) != len(rows) or len(rows) > evaluation["totalCases"]:
        raise ValueError("Inconsistent case identifiers.")
    if len({run["runId"] for run in runs}) != len(runs):
        raise ValueError("Duplicate product run.")
    usage = [row.get("usage", {}) for row in rows + runs]
    pending = evaluation.get("pendingUsage")
    if pending:
        usage.append(pending["usage"])
    ids = Counter(item.get("providerRequestId") for item in usage)
    matched = set()

    def cost(item):
        request = item.get("providerRequestId")
        status = item.get("costStatus", "UNKNOWN")
        amount = item.get("costMicrounits")
        result = {"usage": item.get("usageStatus", "UNKNOWN"), "cost": status,
                  "currency": item.get("currency"), "inputTokens": item.get("inputTokens"),
                  "outputTokens": item.get("outputTokens"),
                  "attempts": [{k: c.get(k) for k in ("provider", "modelVersion", "resource", "number")}
                               for c in item.get("calls", [])]}
        if status == "ESTIMATED":
            result["estimateMicrounits"] = amount
        if (request and request in charges and ids[request] == 1 and currency and currency == item.get("currency")
                and item.get("providerAttempts") == 1 and len(result["attempts"]) == 1):
            matched.add(request)
            result.update(cost="BILLED", billedMicrounits=charges[request])
            if status == "ESTIMATED":
                result["varianceMicrounits"] = charges[request] - amount
        return result

    cases, tasks = [], []
    failures, metrics, formats, reviews = Counter(), Counter(), Counter(), Counter()
    scored = passed = 0
    for row in rows:
        assessment = row.get("assessment", {})
        review = row.get("review", {}).get("verdict", "UNREVIEWED")
        reviews[review] += 1
        fmt = assessment.get("formatStatus", "NOT_EVALUATED")
        formats[fmt] += 1
        ok = assessment.get("qualityPassed")
        scored += isinstance(ok, bool)
        passed += ok is True
        metrics.update(assessment.get("counts", {}))
        reasons = list(assessment.get("failures", []))
        if review == "REJECT":
            reasons.append("REVIEW_REJECTED")
        failures.update(reasons)
        cases.append(dict(ordinal=row["ordinal"], exactGate=row["status"], format=fmt, quality=ok, review=review,
                          scorer=assessment.get("scorer"), failures=reasons, durationMillis=row.get("durationMillis"),
                          accounting=cost(row.get("usage", {}))))
    for run in runs:
        if (run["capabilityId"], run["capabilityVersion"], run["bindingRevision"], run["contractHash"]) != (
                evaluation["capabilityId"], evaluation["version"], evaluation["bindingRevision"], evaluation["contractHash"]):
            raise ValueError("Use the same capability version and application binding.")
        if not run.get("completedAt"):
            raise ValueError("Product run is still running.")
        elapsed = datetime.fromisoformat(run["completedAt"]) - datetime.fromisoformat(run["createdAt"])
        tasks.append(dict(runId=run["runId"], status=run["status"], outcome=run.get("outcome"),
                          error=run.get("errorCode"), stoppedBy=run.get("usage", {}).get("stoppedBy"),
                          durationMillis=round(elapsed.total_seconds() * 1000),
                          accounting=cost(run.get("usage", {}))))
    return dict(source=source, evaluation={key: evaluation.get(key) for key in (
        "evaluationRunId", "datasetKey", "datasetRevision", "capabilityId", "version", "bindingRevision",
        "contractHash", "status", "errorCode", "totalCases")}, recorded=len(rows), formatCounts=formats,
        qualityScored=scored, qualityPassed=passed, taskCounts=metrics, reviews=reviews,
        failureCounts=dict(failures.most_common()), cases=cases, productRuns=tasks,
        productFailures=Counter(r["error"] for r in tasks if r["error"]),
        pendingAccounting=cost(pending["usage"]) if pending else None, unmatchedBillEntries=len(charges)-len(matched))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", required=True)
    parser.add_argument("--app", required=True)
    parser.add_argument("--token-file", required=True)
    parser.add_argument("--evaluation", required=True, type=uuid.UUID)
    parser.add_argument("--run", type=uuid.UUID, action="append", default=[])
    parser.add_argument("--source", choices=["synthetic", "internal"], required=True)
    parser.add_argument("--billing")
    args = parser.parse_args()
    if not re.fullmatch(r"[A-Za-z0-9_-][A-Za-z0-9_.-]{0,127}", args.app):
        parser.error("Invalid application identifier.")
    try:
        token = api.read_token(args.token_file)

        def get(path):
            return api.api_request(args.base_url, f"/api/v1/apps/{args.app}/{path}", token)[1]

        path = f"admin/evaluations/runs/{args.evaluation}"
        report = summarize(get(path), get(path + "/results"), [get(f"runs/{key}") for key in args.run],
                           args.source, api.load_provider_billing(args.billing) if args.billing else (None, {}))
        print(json.dumps(report, ensure_ascii=False, indent=2))
    except (api.EvaluationError, ValueError, KeyError, TypeError) as error:
        parser.error(str(error) if isinstance(error, api.EvaluationError) else
                     "Check evaluation status, run binding, duplicate IDs and response fields.")


if __name__ == "__main__":
    main()
