"""Small in-memory protocol replay for F01. No platform, model or database calls."""
import hashlib
import json
import re
import threading
import time
import uuid
from datetime import datetime, timezone
from pathlib import Path


def schema(direction, capability="text-generation"):
    folder = Path(__file__).resolve().parent / "f01/contracts"
    return json.loads((folder / f"{capability}-{direction}.json").read_text())


CONTRACT = dict(capabilityId="text-generation", version=1, name="Text generation", kind="TEXT_GENERATION",
                inputSchema=schema("input"), outputSchema=schema("output"), outcomes=["COMPLETE"],
                maximumOutputTokens=2048, maximumInputCharacters=48000, timeoutSeconds=90)
# Synthetic contract fingerprint, never substituted for an API hash.
CONTRACT["contractHash"] = hashlib.sha256(json.dumps(CONTRACT, sort_keys=True).encode()).hexdigest()
DETAIL = "/capabilities/text-generation/versions/1"


EXTRACT = "structured-extraction"
EXTRACT_DETAIL = f"/capabilities/{EXTRACT}/versions/1"
EXTRACTION = dict(CONTRACT, capabilityId=EXTRACT, name="Structured extraction", kind="STRUCTURED_EXTRACTION",
                  inputSchema=schema("input", EXTRACT), outputSchema=schema("output", EXTRACT),
                  outcomes=["COMPLETE", "PARTIAL", "INSUFFICIENT_EVIDENCE"])
del EXTRACTION["contractHash"]
EXTRACTION["contractHash"] = hashlib.sha256(json.dumps(EXTRACTION, sort_keys=True).encode()).hexdigest()


def extract(run, source):
    """Synthetic replay only. Match simple one-line labels, never invent missing values."""
    text = source["text"]
    values, evidence, errors = {}, [], []
    for field in source["fields"]:
        name = field["name"]
        labels = "|".join(map(re.escape, (name, field["description"])))
        match = re.search(rf"^(?:{labels})[ \t]*[:：][ \t]*(.+)$", text, re.M)
        item = dict(field=name, status="MISSING", required=field.get("required", False))
        value = None
        if match:
            raw = match[1]
            if field["type"] == "string":
                value = raw
            elif field["type"] == "boolean" and raw in ("true", "false"):
                value = raw == "true"
            elif re.fullmatch(r"-?[0-9]{1,15}(?:\.[0-9]{1,10})?", raw):
                if field["type"] == "number":
                    value = float(raw)
                elif field["type"] == "integer" and "." not in raw:
                    value = int(raw)
            if value is not None:
                start, end = (len(text[:n].encode("utf-16-le")) // 2 for n in match.span(1))
                item.update(status="FOUND", text=raw, startOffset=start, endOffset=end)
        if value is None and item["required"]:
            errors.append(name + " missing")
        values[name] = value
        evidence.append(item)
    outcome = "INSUFFICIENT_EVIDENCE" if errors else "PARTIAL" if None in values.values() else "COMPLETE"
    validation = dict(valid=not errors, errors=errors)
    return dict(run, status="SUCCEEDED", outcome=outcome, validation=dict(validation, fieldEvidence=evidence),
                output=dict(fields=values, validation=validation))


def timestamp(seconds):
    return datetime.fromtimestamp(seconds, timezone.utc).isoformat(timespec="milliseconds")


class Replay:
    def __init__(self):
        self.cancelled = {}
        self.lock = threading.Lock()
        self.requests = {}
        self.runs = {"product-a": {}, "product-b": {}}
        for minutes, prompt, failure in [
            (43, "生成一条发票开具提醒", None),
            (26, "整理本周活动安排", "EXTERNAL_OUTCOME_UNKNOWN"),
            (11, "提醒顾客关注物流动态", None),
            (3, "为一笔订单生成简短确认语", None),
        ]:
            self.runs["product-a"][str(uuid.uuid4())] = (time.time() - 60 * minutes, prompt, failure)

    def request(self, app, path, headers, body, cancel=False):
        if path == "/capabilities":
            return 200, [CONTRACT, EXTRACTION]
        if path == DETAIL:
            return 200, CONTRACT
        if path == EXTRACT_DETAIL:
            return 200, EXTRACTION
        if path.endswith("/events"):
            return 503, {"code": "REPLAY_POLL_ONLY"}
        with self.lock:
            runs = self.runs[app]
            if path in (DETAIL + "/runs", EXTRACT_DETAIL + "/runs"):
                text = json.loads(body)["input"]["text"]
                source = json.loads(body)["input"] if path.startswith(EXTRACT_DETAIL) else text
                if isinstance(source, dict):
                    fields = source["fields"]
                    if any(not isinstance(f, dict) or not isinstance(f.get("name"), str)
                           or not re.fullmatch(r"[A-Za-z][A-Za-z0-9_]{0,63}", f["name"])
                           or not isinstance(f.get("description"), str) or not 1 <= len(f["description"]) <= 500
                           or f.get("type") not in ("string", "number", "integer", "boolean")
                           or not isinstance(f.get("required", False), bool)
                           for f in fields) or len({f["name"] for f in fields}) != len(fields):
                        return 422, {"code": "INVALID_INPUT"}
                key = (app, headers["Idempotency-Key"])
                run_id = self.requests.get(key)
                if run_id and runs[run_id][1] != source:
                    return 409, {"code": "IDEMPOTENCY_CONFLICT"}
                if not 1 <= len(text) <= CONTRACT["maximumInputCharacters"]:
                    return 422, {"code": "INVALID_INPUT"}
                if not run_id:
                    run_id = str(uuid.uuid4())
                    self.requests[key] = run_id
                    runs[run_id] = (time.time(), source, None)
                run = self.snapshot(run_id, *runs[run_id])
                location = f"/api/v1/apps/{app}/runs/{run_id}"
                return 202, dict(runId=run_id, status=run["status"], createdAt=run["createdAt"],
                                 location=location, events=location + "/events")
            if path == "/runs?limit=20":
                return 200, [self.snapshot(i, *runs[i]) for i in list(reversed(runs))[:20]]
            run_id = path.split("/")[-1].lower()
            if run_id in runs:
                run = self.snapshot(run_id, *runs[run_id])
                if cancel:
                    accepted = run["status"] in ("QUEUED", "RUNNING")
                    if accepted:
                        self.cancelled[run_id] = timestamp(time.time())
                    return 200, dict(run=self.snapshot(run_id, *runs[run_id]), cancelRequested=accepted)
                return 200, run
            return 404, {"code": "RUN_NOT_FOUND"}

    def snapshot(self, run_id, created, source, failure):
        extraction = isinstance(source, dict)
        contract = EXTRACTION if extraction else CONTRACT
        text = source["text"] if extraction else source
        age = time.time() - created
        run = dict(runId=run_id, createdAt=timestamp(created), capabilityId=contract["capabilityId"],
                   capabilityVersion=1, bindingRevision=1, contractHash=contract["contractHash"],
                   usage={}, progressPercent=0, status="QUEUED")
        if run_id in self.cancelled:
            return dict(run, status="CANCELLED", completedAt=self.cancelled[run_id])
        if age < 0.55:
            return run
        if age < 1.8:
            return dict(run, status="RUNNING", progressPercent=60)
        run.update(completedAt=timestamp(created + 1.8), progressPercent=100)
        if failure:
            return dict(run, status="FAILED", errorCode=failure,
                        usage={"usageStatus": "UNKNOWN", "costStatus": "UNKNOWN"})
        length = len(text.encode("utf-16-le")) // 2
        usage = dict(model="local-deterministic", estimated=True, pricingConfigured=False,
                     inputTokens=(length + 3) // 4, outputTokens=(length + 7) // 8,
                     costMicrounits=0, usageStatus="ESTIMATED", costStatus="UNKNOWN")
        if extraction:
            return extract(dict(run, usage=usage), source)
        return dict(run, status="SUCCEEDED", outcome="COMPLETE", usage=usage,
                    validation={"valid": True, "errors": [], "schemaDialect": "2020-12"},
                    output={"text": "离线模型桩已收到请求：" + text.strip()})
