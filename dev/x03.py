"""Offline X03 replay against disposable PostgreSQL, two simulated deployments and a packaged API."""
import argparse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
import signal
import socket
import sys
import tempfile
from threading import Event, Thread
import time

import w02
from w02 import fixture, sql

sys.path.insert(0, str(Path(__file__).resolve().parent / "a04"))
from replay import Client, BANNER, CONTROL, CASES, verify

VERSION = "/admin/apps/product-a/capabilities/text-generation/versions/1"
EVAL = "/admin/evaluations"
SAMPLES = ["水彩基础 09:00 画室 A", "构图练习 14:30 教室 B", "摄影入门 16:00 东门"]
MODELS = {"old": "mock-original", "new": "mock-served", "backup": "mock-spare",
          "off": "mock-disabled", "unknown": "mock-unpriced"}


class Provider(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def do_POST(self):
        req = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        model = req["model"]
        mode = self.server.mode
        self.server.hits.append(model)
        assert self.path == "/v1/chat/completions" and model in MODELS.values()
        assert "X-Platform-Local-Call" not in self.headers
        old = model == MODELS["old"]
        usage = dict(prompt_tokens=12, completion_tokens=6 if old else 8, total_tokens=18 if old else 20)
        reply = dict(id=f"mock-{len(self.server.hits)}", model=model, created=1, object="chat.completion")
        if "response_format" in req:
            fmt = req["response_format"]
            assert fmt["type"] == "json_schema" and fmt["json_schema"]["strict"]
            assert fmt["json_schema"]["schema"]["properties"]["candidates"]
            case = CASES["BANNER-m4-wrong-length"] if mode == "invalid" else CONTROL
            text = json.dumps(case["fixedResponse"], ensure_ascii=False)
        else:
            text = req["messages"][-1]["content"]
            assert text in SAMPLES
            if old and text == SAMPLES[-1]:
                text = text.split()[0]
        time.sleep(.012 if old else .022)
        self.send_response(200)
        if not req.get("stream"):
            choice = dict(index=0, message=dict(role="assistant", content=text), finish_reason="stop")
            body = json.dumps(dict(reply, choices=[choice], usage=usage)).encode()
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return
        assert req["stream_options"]["include_usage"]
        self.send_header("Content-Type", "text/event-stream")
        self.end_headers()
        reply["object"] = "chat.completion.chunk"

        def frame(**values):
            self.wfile.write(("data: " + json.dumps(dict(reply, **values)) + "\n\n").encode())

        try:
            for offset in range(0, len(text), 6):
                frame(choices=[dict(index=0, delta=dict(role="assistant", content=text[offset:offset+6]),
                                    finish_reason=None)])
                if mode == "cancel":
                    time.sleep(.15)
                if mode == "interrupt" and offset >= 54:
                    return
            frame(choices=[dict(index=0, delta=dict(content=""), finish_reason="stop")])
            frame(choices=[], usage=usage)
            self.wfile.write(b"data: [DONE]\n\n")
        except (BrokenPipeError, ConnectionResetError):
            if mode == "cancel":
                self.server.cancelled.set()


def config(ref):
    return dict(textModel=ref, extractionModel="local-deterministic", systemPrompt="Repeat exactly.",
                maximumOutputTokens=256, budgetLimit=50000000, dailyBudgetLimit=100000000, timeoutSeconds=30)


def evaluate(client, name, revision):
    run = client.request(EVAL + "/runs", dict(datasetKey="x03-samples", datasetRevision=1,
                         capabilityId="text-generation", version=1, minimumScore=1,
                         bindingRevision=revision, timeoutSeconds=60), 202)
    path = EVAL + "/runs/" + run["evaluationRunId"]
    deadline = time.monotonic() + 45
    while run["status"] in ("QUEUED", "RUNNING") and time.monotonic() < deadline:
        time.sleep(.1)
        run = client.request(path)
    rows = client.request(path + "/results")
    assert run["status"] == "SUCCEEDED" and len(rows) == 3, run
    assert run["passedCases"] == (2 if name == "old" else 3)
    assert [r["expectedOutput"]["text"] for r in rows] == SAMPLES
    for row in rows:
        usage = row["usage"]
        check_usage(usage, name)
        assert row["durationMillis"] > 0
    print(name, run["passedCases"], [r["durationMillis"] for r in rows],
          "UNKNOWN" if name == "unknown" else sum(r["usage"]["costMicrounits"] for r in rows), run["evaluationRunId"], flush=True)
    return path, rows


def check_usage(usage, name):
    assert usage["usageStatus"] == ("ESTIMATED" if name == "unknown" else "CONFIRMED"), usage
    assert usage["model"] == "@" + name
    assert usage["providerRequestId"].startswith("mock-")
    assert usage["inputTokens"] == 12 and usage["outputTokens"] == (6 if name == "old" else 8)
    assert usage["calls"] == [dict(resource="@" + name, number=1, provider="openai" if name == "old" else "vllm",
                                   modelVersion=MODELS[name])], usage
    if name == "unknown":
        assert not usage["pricingConfigured"] and usage["costStatus"] == "UNKNOWN"
    else:
        assert usage["costStatus"] == "ESTIMATED" and usage["costMicrounits"] == (24 if name == "old" else 48)


def ledger(run, name):
    u = run["usage"]
    check_usage(u, name)
    rid = run["runId"]
    row = json.loads(sql(f"""
        select json_build_array(r.model_calls, a.model_id, a.input_tokens, a.output_tokens,
               a.provider_request_id, a.actual_cost, l.amount, l.detail,
               (select count(*) from platform_audit_events where resource_id=r.run_id::text and action='RUN_COMPLETED'))
          from ai_runs r join ai_run_attempts a using(run_id) join platform_budget_ledger l using(run_id)
         where r.run_id='{rid}' and a.status='SUCCEEDED' and l.entry_type='SETTLEMENT'
    """))
    assert row[:7] == [u["calls"], u["model"], u["inputTokens"], u["outputTokens"],
                       u["providerRequestId"], u["costMicrounits"], u["costMicrounits"]], row
    assert all(row[7][k] == u[k] for k in ("model", "inputTokens", "outputTokens", "providerRequestId",
                                          "costMicrounits", "pricingConfigured"))
    assert row[8] == int(run["status"] == "SUCCEEDED")


def generate(client, name):
    path = "/runs/" + client.submit("text-generation", {"text": SAMPLES[0]})["runId"]
    events = client.events(path)
    run = client.request(path)
    assert run["status"] == "SUCCEEDED" and run["output"]["text"] == SAMPLES[0], run
    assert any(kind == "delta" for _, kind, _ in events)
    ledger(run, name)
    return run


def streams(client, mock):
    binding = client.setup(BANNER, "@new|@backup")
    for mode, error in [("normal", None), ("invalid", "OUTPUT_INVALID"),
                        ("interrupt", "STREAM_INTERRUPTED"), ("cancel", "RUN_CANCELLED")]:
        mock.mode = mode
        before = len(mock.hits)
        case = CASES["BANNER-m4-wrong-length"] if mode == "invalid" else CONTROL
        path = "/runs/" + client.submit(BANNER, case["input"])["runId"]
        prefix = client.events(path, stop=True)
        if mode == "cancel":
            client.request(path, method="DELETE")
            assert mock.cancelled.wait(3), "upstream connection remained open"
        events = prefix + client.events(path, prefix[-1][0])
        assert events == client.events(path)
        run, row = verify(client, path, events, BANNER, binding, error)
        assert mock.hits[before:] == [MODELS["new"]]
        if mode in ("normal", "invalid"):
            ledger(run, "new")
        else:
            assert run["usage"]["costStatus"] == "UNKNOWN"
            assert sql(f"""select entry_type from platform_budget_ledger
                           where run_id='{run["runId"]}' and entry_type!='RESERVATION'""") == "RECONCILIATION"
        print(mode, row["status"], row["deltas"], flush=True)
    mock.mode = "normal"


def exercise(client, mock):
    client.check_contract()
    refs = {d["reference"] for d in client.request("/admin/apps/product-a/deployments")}
    assert {"@old", "@new", "@backup", "@unknown"} <= refs and "@off" not in refs
    assert client.request(VERSION + "/candidates", config("@off"), 503)["code"] == "MODEL_DISABLED"
    cases = [dict(input={"text": s}, expectedOutput={"text": s}) for s in SAMPLES]
    client.request(EVAL + "/datasets", dict(datasetKey="x03-samples", cases=cases), 201)
    old = client.request(VERSION + "/activate", dict(config("@old"), expectedRevision=1))
    first = generate(client, "old")
    _, rows = evaluate(client, "old", old["bindingRevision"])
    new = client.request(VERSION + "/candidates", config("@new"))
    path, results = evaluate(client, "new", new["bindingRevision"])
    assert [r["caseId"] for r in rows] == [r["caseId"] for r in results]
    promoted = client.request(VERSION + "/promote", dict(expectedCurrentRevision=old["bindingRevision"],
                              candidateBindingRevision=new["bindingRevision"], evaluationRunId=path.split("/")[-1]))
    second = generate(client, "new")
    streams(client, mock)
    client.request(VERSION + "/rollback", dict(expectedCurrentRevision=promoted["bindingRevision"],
                   targetBindingRevision=old["bindingRevision"]))
    generate(client, "old")
    for run, name in [(first, "old"), (second, "new")]:
        historical = client.request("/runs/" + run["runId"])
        assert historical == run
        ledger(historical, name)
    assert client.request(path + "/results") == results
    print("PASS rollback, audit, ledger", first["runId"], second["runId"], flush=True)
    unpriced = client.request(VERSION + "/candidates", config("@unknown"))
    evaluate(client, "unknown", unpriced["bindingRevision"])
    assert sql(f"""select count(*) from platform_audit_events where resource_id='text-generation'
                  and ((action='BINDING_PROMOTED' and detail->>'evaluationRunId'='{path.split("/")[-1]}')
                    or (action='BINDING_ROLLED_BACK' and detail->>'targetBindingRevision'='{old["bindingRevision"]}'))""") == "2"
    assert MODELS["off"] not in mock.hits and MODELS["backup"] not in mock.hits
    print("PASS UNKNOWN, no disabled or backup hits", flush=True)


def port():
    with socket.socket() as sock:
        sock.bind((fixture.HOST, 0))
        return sock.getsockname()[1]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--upgrade", action="store_true")
    args = parser.parse_args()
    if not __debug__:
        raise RuntimeError("Assertions required")
    fixture.DB_PORT = port()
    with tempfile.TemporaryDirectory(prefix="x03-", dir="/tmp") as tmp:
        w02.state = state = Path(tmp)
        with fixture.database(state) as (env, _), ThreadingHTTPServer((fixture.HOST, 0), Provider) as mock:
            fixture.API_PORT = port()
            client = Client(fixture.API_PORT)
            mock.hits, mock.mode, mock.cancelled = [], "normal", Event()
            thread = Thread(target=mock.serve_forever, daemon=True)
            thread.start()
            try:
                env.update(PLATFORM_RUNTIME_WORKER_ENABLED="true", PLATFORM_WORKER_POLL_INTERVAL="PT0.05S",
                           PLATFORM_MODEL_RETRY_ATTEMPTS="1",
                           PLATFORM_BILLING_MODEL_RATES="@old=1000000/2000000;@new=2000000/3000000")
                if args.upgrade:
                    base = fixture.ROOT / "target/x03-base.jar"
                    assert base.is_file()
                    with fixture.app(state, env, "development", jar=base):
                        w02.verify_migrations(24)
                        path = "/runs/" + client.submit("text-generation", {"text": SAMPLES[0]})["runId"]
                        client.events(path)
                        previous = client.request(path)
                        assert previous["status"] == "SUCCEEDED"
                deployments = {k: dict(provider="openai" if k == "old" else "vllm", model=v,
                                      grants=["local-development-tenant/product-a"], disabled=k == "off",
                                      url=f"http://127.0.0.1:{mock.server_port}/v1") for k, v in MODELS.items()}
                env["SPRING_APPLICATION_JSON"] = json.dumps({"platform.routing.deployments": deployments})
                with fixture.app(state, env, "development"):
                    w02.verify_migrations(24)
                    if args.upgrade:
                        assert previous == client.request(path)
                        print("PASS retained V24 run", previous["runId"], flush=True)
                    exercise(client, mock)
            finally:
                mock.shutdown()
                thread.join()


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(1))
    main()
