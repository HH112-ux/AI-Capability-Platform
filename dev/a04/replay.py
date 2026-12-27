"""Exercise the packaged A04 application and replay interleaved consumer events."""
import argparse
from contextlib import closing
import hashlib
from http.client import HTTPConnection
import json
import uuid

from isolated import BUILD, CASES, JAR, ROOT, isolated

PROFILE = "course-profile"
BANNER = "text-candidates"
BASE = "/api/v1/apps/product-a"
TERMINAL = {"completed": "SUCCEEDED", "cancelled": "CANCELLED", "failed": "FAILED"}
CONTROL = CASES["BANNER-m4-control"]


class Client:
    def __init__(self, port):
        self.port = port

    def check_contract(self):
        with closing(HTTPConnection("127.0.0.1", self.port, timeout=20)) as conn:
            conn.request("GET", "/v3/api-docs")
            response = conn.getresponse()
            assert response.status == 200, ("GET /v3/api-docs", response.status)
            assert json.load(response) == json.loads((ROOT / "docs/openapi/platform-v1.json").read_text())

    def request(self, path, body=None, expected=200, *, key=None, method=None, app="product-a"):
        headers = {"Content-Type": "application/json"}
        if key:
            headers["Idempotency-Key"] = key
        with closing(HTTPConnection("127.0.0.1", self.port, timeout=20)) as conn:
            conn.request(method or ("GET" if body is None else "POST"), f"/api/v1/apps/{app}" + path,
                         None if body is None else json.dumps(body).encode(), headers)
            response = conn.getresponse()
            result = json.load(response)
            assert response.status == expected, (path, response.status, result.get("code"))
            return result

    def setup(self, name, model):
        contracts = ROOT / "src/main/resources/contracts"
        release = self.request("/admin/capabilities/releases", dict(
            kind=name.upper().replace("-", "_"),
            executionPlan=dict(executor=name, executorVersion=1),
            inputSchema=(contracts / f"{name}-input.json").read_text(),
            outputSchema=(contracts / f"{name}-output.json").read_text()), 201)
        assert (release["capabilityId"], release["version"]) == (name, 1)
        binding = self.request(f"/admin/apps/product-a/capabilities/{name}/versions/1/activate", dict(
            textModel=model, extractionModel=model, systemPrompt="Return synthetic JSON.",
            maximumOutputTokens=1024, budgetLimit=50000000, dailyBudgetLimit=100000000,
            timeoutSeconds=30, expectedRevision=0))
        assert binding["status"] == "ACTIVE"
        return binding

    def submit(self, name, payload, key=None, expected=202):
        return self.request(f"/capabilities/{name}/versions/1/runs", dict(input=payload, mode="ASYNC"),
                            expected, key=key or str(uuid.uuid4()))

    def events(self, path, cursor=0, *, stop=False, disconnect=False):
        with closing(HTTPConnection("127.0.0.1", self.port, timeout=20)) as conn:
            suffix = "?cancelOnDisconnect=true" if disconnect else ""
            conn.request("GET", BASE + path + "/events" + suffix, headers={"Last-Event-ID": str(cursor)})
            with conn.getresponse() as response:
                assert response.status == 200 and response.getheader("Content-Type").startswith("text/event-stream")
                messages, event = [], {}
                for raw in response:
                    line = raw.decode().rstrip("\r\n")
                    if line.startswith(":"):
                        continue
                    if line:
                        field, _, value = line.partition(":")
                        event[field] = value.lstrip()
                    elif event:
                        seq = int(event["id"]) if "id" in event else None
                        messages.append((seq, event["event"], json.loads(event["data"])))
                        if stop and event["event"] == "delta":
                            return messages
                        event = {}
                assert not stop and not event
                return messages


def consume(messages):
    """Consumer reference. Never expose a draft as a validated result."""
    drafts = ["", "", ""]
    ready = None
    closed = False
    for _, kind, data in messages:
        if kind == "snapshot":
            assert closed
            continue
        assert not closed
        if kind == "delta":
            index = data["candidateIndex"]
            assert 1 <= index <= 3 and data["textDelta"] and "text" not in data
            drafts[index - 1] += data["textDelta"]
        elif kind in TERMINAL:
            closed = True
            if kind == "completed":
                assert data["status"] == "SUCCEEDED" and data["validation"]["valid"]
                ready = data["candidates"]
                assert drafts == [item["text"] for item in ready]
            drafts = ["", "", ""]
    return drafts, ready


def interleave(completed):
    parts = []
    for offset, order in [(slice(None, 4), [2, 1, 3]), (slice(4, None), [1, 3, 2])]:
        for i in order:
            text = completed["candidates"][i - 1]["text"][offset]
            parts.append((len(parts) + 1, "delta", dict(candidateIndex=i, textDelta=text)))
    drafts, ready = consume(parts[:3])
    assert drafts == [item["text"][:4] for item in completed["candidates"]] and ready is None
    for kind, status in TERMINAL.items():
        terminal = completed if kind == "completed" else dict(status=status)
        drafts, ready = consume(parts + [(7, kind, terminal)])
        assert not any(drafts) and ready == (completed["candidates"] if kind == "completed" else None)
    return [data["candidateIndex"] for _, _, data in parts]


def verify(client, path, messages, capability, binding, error):
    run = client.request(path)
    assert messages[-1] == (None, "snapshot", run)
    assert [seq for seq, _, _ in messages[:-1]] == list(range(1, run["lastEventId"] + 1))
    assert [(seq, kind) for seq, kind, _ in messages if kind in TERMINAL] == [messages[-2][:2]]
    seq, kind, terminal = messages[-2]
    assert terminal["status"] == run["status"] == TERMINAL[kind]
    assert terminal.get("errorCode") == run.get("errorCode") == error
    assert run["runId"] == path.split("/")[-1] and run["capabilityId"] == capability
    descriptor = client.request(f"/capabilities/{capability}/versions/1")
    assert run["capabilityVersion"] == descriptor["version"] == 1
    assert run["contractHash"] == descriptor["contractHash"]
    if binding:
        assert run["bindingRevision"] == binding["bindingRevision"]
        assert run["contractHash"] == binding["contractHash"]
    deltas = [n for n, event, _ in messages if event == "delta"]
    if error is None:
        assert kind == "completed" and run["validation"]["valid"] and run["output"]
    else:
        assert run.get("output") is None and "candidates" not in terminal
    if capability == BANNER:
        assert deltas and deltas[-1] == run["lastDeltaEventId"]
        drafts, ready = consume(messages)
        assert not any(drafts)
        if not error:
            assert ready == run["output"]["candidates"] == CONTROL["fixedResponse"]["candidates"]
            for field in ["validation", "usage", "outcome"]:
                assert terminal[field] == run[field]
            assert run["usage"]["usageStatus"] == "CONFIRMED"
        else:
            assert ready is None
            if error == "OUTPUT_INVALID":
                assert kind == "failed" and run["output"] is None and run["usage"]["usageStatus"] == "CONFIRMED"
                assert terminal["validation"] == run["validation"] and not run["validation"]["valid"]
                assert [x["code"] for x in run["validation"]["failures"]] == ["LENGTH_MISMATCH"] * 3
            elif error == "STREAM_INTERRUPTED":
                assert kind == "failed" and terminal["outcome"] == run["outcome"] == "INTERRUPTED"
                assert terminal["lastDeltaEventId"] == deltas[-1]
            else:
                assert kind == "cancelled"
        assert client.events(path, seq) == [messages[-1]]
    else:
        assert not deltas and "candidates" not in terminal
    return run, dict(runId=run["runId"], capability=capability, version=run["capabilityVersion"],
                     revision=run["bindingRevision"], contractHash=run["contractHash"],
                     status=run["status"], error=error, usage=run["usage"]["usageStatus"],
                     events=seq, deltas=len(deltas))


def exercise(client, mock):
    results = []
    bindings = {PROFILE: client.setup(PROFILE, "local-deterministic"), BANNER: client.setup(BANNER, "@banner")}
    prompt = "为一笔订单生成简短确认语"
    for name, payload in [
        ("text-generation", dict(text=prompt)),
        ("structured-extraction", dict(text="quantity: 42", fields=[
            dict(name="quantity", description="quantity", type="integer", required=True)])),
        (PROFILE, CASES["PROFILE-grounded"]["input"])
    ]:
        key = str(uuid.uuid4())
        receipt = client.submit(name, payload, key)
        path = "/runs/" + receipt["runId"]
        run, row = verify(client, path, client.events(path), name, bindings.get(name), None)
        if name == "text-generation":
            assert prompt in run["output"]["text"]
            assert client.submit(name, payload, key)["runId"] == receipt["runId"]
            client.submit(name, dict(text="changed"), key, 409)
            client.request(path, expected=404, app="product-b")
        elif name == "structured-extraction":
            assert run["output"]["fields"] == {"quantity": 42}
        else:
            assert payload["title"] in run["output"]["summary"]
        results.append(row)
    invalid = client.submit(BANNER, CASES["BANNER-missing-input"]["input"], expected=422)
    assert invalid["code"] == "INVALID_INPUT" and invalid["errors"] and "runId" not in invalid
    assert not mock.calls
    for mode, error in [("resume", None), ("invalid", "OUTPUT_INVALID"),
                        ("cancel", "RUN_CANCELLED"), ("disconnect", "RUN_CANCELLED"),
                        ("interrupt", "STREAM_INTERRUPTED")]:
        mock.mode = mode
        case = CASES["BANNER-m4-wrong-length"] if mode == "invalid" else CONTROL
        path = "/runs/" + client.submit(BANNER, case["input"])["runId"]
        prefix = client.events(path, stop=True, disconnect=mode == "disconnect")
        cursor = prefix[-1][0]
        if mode == "cancel":
            client.request(path, method="DELETE")
        suffix = client.events(path, cursor)
        messages = prefix + suffix
        assert messages == client.events(path)
        run, row = verify(client, path, messages, BANNER, bindings[BANNER], error)
        if mode == "resume":
            assert any(event == "delta" for _, event, _ in suffix)
            order = interleave(messages[-2][2])
        results.append(dict(row, mode=mode, cursor=cursor))
        assert mock.calls == [item["mode"] for item in results if "mode" in item]
    return dict(runs=results, replayOnlyOrder=order, invalidInput=422, idempotencyConflict=409, crossApp=404)


def check_outbox(rows, runs):
    assert sorted(row["id"] for row in rows) == sorted(run["runId"] for run in runs)
    for row in rows:
        payload = row["payload"]
        assert row["event"] != "run.delta"
        assert set(payload) <= {"status", "outcome", "errorCode", "lastDeltaEventId", "stoppedBy"}
        assert payload["status"] == next(r["status"] for r in runs if r["runId"] == row["id"])


if __name__ == "__main__":
    if not __debug__:
        raise SystemExit("Assertions must be enabled")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check-openapi", action="store_true",
                        help="Also compare the live packaged OpenAPI after the Run checks")
    args = parser.parse_args()
    with isolated() as (port, provider, outbox):
        client = Client(port)
        evidence = exercise(client, provider)
        rows = outbox()
        check_outbox(rows, evidence["runs"])
        evidence.update(outboxTerminals=len(rows))
        if args.check_openapi:
            client.check_contract()
            evidence["openApiMatched"] = True
    log = (BUILD / "server.log").read_text()
    invalid_id = next(run["runId"] for run in evidence["runs"] if run["error"] == "OUTPUT_INVALID")
    assert f"runId={invalid_id} errorCode=OUTPUT_INVALID exceptionClass=ApiException" in log
    for marker in ("纸上观鸟", "第一条候选文案内容甲", "Java 后端实战", "为一笔订单生成简短确认语"):
        assert marker not in log
    evidence["jarSHA256"] = hashlib.sha256(JAR.read_bytes()).hexdigest()
    report = json.dumps(evidence, indent=2)
    (BUILD / "results.json").write_text(report + "\n")
    print(report)
