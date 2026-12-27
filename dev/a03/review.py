"""Case-ID review client for the disposable A03 replay."""
import argparse
from collections import Counter
import hashlib
import http.client
import json
from pathlib import Path
import uuid

HERE = Path(__file__).resolve().parent
A02 = HERE.parent / "a02"
REVISION = "a02-synthetic-v1"
OBSERVED = "feeb53e5fe87fe600dcc3c0a409cbe82d79b0e38d07faef960f5f42247520070"
REASONS = ("INPUT_SUPPORTED", "MISSING_EVIDENCE", "DUPLICATE_CANDIDATES", "OTHER_QUALITY")


def observations():
    data = (HERE.parents[1] / "target/a02/observed.jsonl").read_bytes()
    if hashlib.sha256(data).hexdigest() != OBSERVED:
        raise ValueError("A02 observation revision changed")
    rows = [json.loads(line) for line in data.splitlines()]
    return {row["caseId"]: row for row in rows}


def sample_uuid(run, key):
    return str(uuid.uuid5(uuid.UUID(run), REVISION + "/" + key))


class Review:
    def __init__(self, port, run):
        self.port = port
        self.run = run
        self.path = "/api/v1/apps/product-a/admin/evaluations/runs/" + str(uuid.UUID(run))
        self.observed = observations()

    def request(self, suffix, body=None):
        connection = http.client.HTTPConnection("127.0.0.1", self.port, timeout=8)
        try:
            connection.request("POST" if body else "GET", self.path + suffix,
                               json.dumps(body) if body else None, {"Content-Type": "application/json"})
            response = connection.getresponse()
            data = response.read()
            return response.status, json.loads(data) if data else None
        finally:
            connection.close()

    def snapshot(self):
        status, run = self.request("")
        if status != 200 or run["datasetKey"] != REVISION or run["datasetRevision"] != 1 or run["status"] != "SUCCEEDED":
            raise ValueError("Synthetic evaluation unavailable")
        status, rows = self.request("/results")
        if status != 200:
            raise ValueError("Results unavailable")
        by_id = {r["caseId"]: r for r in rows}
        expected = {sample_uuid(self.run, k) for k, v in self.observed.items() if v["result"] != "INVALID_INPUT"}
        if set(by_id) != expected or len(rows) != len(expected) or run["totalCases"] != len(expected):
            raise ValueError("Evaluation manifest mismatch")
        register = {}
        for key, obs in self.observed.items():
            uid = sample_uuid(self.run, key)
            row = by_id.get(uid, {})
            if obs["outputAvailable"] != (row.get("output") is not None):
                raise ValueError("Output availability mismatch")
            review = row.get("review")
            state = {"INVALID_INPUT": "INPUT_422_NO_RUN", "OUTPUT_INVALID": "FAILED_NO_OUTPUT",
                     "COMPLETE": "PENDING"}[obs["result"]]
            entry = {"caseId": key, "group": obs["group"], "state": state}
            if row:
                entry.update(evaluationCaseId=uid, exactGate=row["status"])
            if state == "INPUT_422_NO_RUN":
                entry.update(submissionStatus=obs["submissionStatus"])
            elif state == "FAILED_NO_OUTPUT":
                entry.update(errorCode=row["errorCode"])
            if review:
                entry.update(state=review["verdict"], reason=review["reason"], reviewer=review["reviewer"], at=review["at"])
            register[key] = entry
        return register, by_id

    def export(self):
        register, _ = self.snapshot()
        return dict(corpusRevision=REVISION, datasetRevision=1, evaluationRunId=self.run,
                    counts=dict(Counter(r["state"] for r in register.values())), cases=list(register.values()))

    def submit(self, key, verdict, reason, duplicate=False):
        register, _ = self.snapshot()
        old = register[key]
        if old["state"] in ("INPUT_422_NO_RUN", "FAILED_NO_OUTPUT"):
            raise ValueError("No reviewable output")
        if old["state"] != "PENDING" and not duplicate:
            return {"action": "SKIPPED_REVIEWED", **old}
        suffix = "/results/" + old["evaluationCaseId"] + "/review"
        status, response = self.request(suffix, dict(verdict=verdict, reason=reason))
        if status != 204 and not (status == 409 and response.get("code") == "REVIEW_UNAVAILABLE"):
            raise ValueError(f"Review failed ({status})")
        current = self.snapshot()[0][key]
        if current["state"] not in ("ACCEPT", "REJECT"):
            raise ValueError("No stored verdict after POST")
        if status == 204 and (current["state"], current["reason"]) != (verdict, reason):
            raise ValueError("Submitted decision differs from readback")
        return {"http": status, **current}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("session", type=Path)
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("export")
    commands.add_parser("pending")
    show = commands.add_parser("show")
    show.add_argument("caseId")
    submit = commands.add_parser("submit")
    submit.add_argument("caseId")
    submit.add_argument("verdict", choices=["ACCEPT", "REJECT"])
    submit.add_argument("reason", choices=REASONS)
    args = parser.parse_args()
    session = json.loads(args.session.read_text())
    client = Review(session["port"], session["run"])
    if args.command == "export":
        result = client.export()
    elif args.command == "submit":
        result = client.submit(args.caseId, args.verdict, args.reason)
    else:
        register, rows = client.snapshot()
        if args.command == "pending":
            result = [key for key, entry in register.items() if entry["state"] == "PENDING"]
        else:
            entry = register[args.caseId]
            result = dict(entry)
            row = rows.get(entry.get("evaluationCaseId"), {})
            if row.get("output") is not None:
                result["output"] = row["output"]
                result["input"] = session["inputs"][args.caseId]
    print(json.dumps(result, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
