"""Read-only probes against provisioned IdP test identities. Never mutate target state."""
import argparse
import importlib.util
import json
from pathlib import Path
import re
import time

spec = importlib.util.spec_from_file_location("readiness", Path(__file__).with_name("check-model-readiness.py"))
api = importlib.util.module_from_spec(spec)
spec.loader.exec_module(api)
EXPECTED = {
    "valid": 200, "wrong-audience": 401, "missing-claims": 401, "expired": 401,
    "new-key": 200, "retired-key": 401, "wrong-app": 403, "disabled-app": 403,
    "disabled-tenant": 403, "revoked": 403, "old-after-restore": 403, "renewed": 200,
    "reviewer": 200, "revoked-reviewer": 403,
}


def probe(base, app, name, token_dir):
    if not re.fullmatch(r"[A-Za-z0-9_-]{1,128}", app):
        raise api.EvaluationError("Invalid application identifier")
    endpoint = "tools/proposals?limit=1" if name.endswith("reviewer") else "knowledge/spaces"
    token = api.read_token(str(token_dir / name))
    start = time.monotonic()
    try:
        status, _ = api.api_request(base, f"/api/v1/apps/{app}/{endpoint}", token, timeout=10)
    except api.ApiCallError as exc:
        status = exc.status
    return {"case": name, "status": status, "expected": EXPECTED[name], "passed": status == EXPECTED[name],
            "observedAt": api.utc_now(), "requestMillis": round((time.monotonic() - start) * 1000, 2)}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", required=True)
    parser.add_argument("--application", required=True)
    parser.add_argument("--token-dir", type=Path, required=True)
    parser.add_argument("--case", choices=EXPECTED, action="append")
    args = parser.parse_args()
    try:
        results = [probe(args.base_url, args.application, case, args.token_dir) for case in args.case or EXPECTED]
    except api.EvaluationError:
        raise SystemExit("Access probe could not read a private token or validate the target.")
    print(json.dumps({"observations": results, "source": api.source_metadata(),
                      "productionReleaseAuthorized": False}, indent=2))
    raise SystemExit(0 if all(row["passed"] for row in results) else 1)
