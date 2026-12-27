"""K04 disposable prompt comparison. No existing database, model or application accepted."""
import argparse
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from importlib import import_module
import json
import os
from pathlib import Path
import secrets
import socket
import subprocess
import sys
import tempfile
from threading import Lock, Thread
import time
from urllib.error import URLError

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
fixture = import_module("check-p02")
fixture.API_PORT, fixture.DB_PORT = 19404, 15404
HOST = fixture.HOST
ORIGIN = f"http://{HOST}:18404"
ADMIN = "/api/v1/apps/product-a/admin"
CAP = ADMIN + "/apps/product-a/capabilities/text-generation"
VERSION = CAP + "/versions/1"
RUNS = ADMIN + "/evaluations/runs"
SCOPE = "platform.catalog.manage"
PROMPTS = [
    "写一条中文课程提醒。\n概括活动，保留课程名。",
    "写一条中文课程提醒。\n保留课程名和时间，省略地点。",
    "写一条中文课程提醒。\n按课程名、时间、地点排列，用空格分隔。"
]
SAMPLES = ["水彩基础 09:00 画室 A", "构图练习 14:30 教室 B", "摄影入门 16:00 东门"]
CASES = [dict(input={"text": s}, expectedOutput={"text": s}) for s in SAMPLES]
DATA = dict(datasetKey="k04-reminders", datasetRevision=1, capabilityId="text-generation",
            version=1, minimumScore=1)


class LocalModel(BaseHTTPRequestHandler):
    """Deterministic Ollama protocol fixture. No model inference."""
    def log_message(self, *args):
        pass

    def do_POST(self):
        if self.path != "/api/chat":
            return self.send_error(404)
        if self.headers.get("Transfer-Encoding") == "chunked":
            data = bytearray()
            while size := int(self.rfile.readline(64), 16):
                if not 0 < size <= 65536 - len(data):
                    return self.send_error(413)
                data.extend(self.rfile.read(size))
                self.rfile.read(2)
        else:
            size = int(self.headers.get("Content-Length", "0"))
            if not 0 < size <= 65536:
                return self.send_error(400)
            data = self.rfile.read(size)
        req = json.loads(data)
        messages = req["messages"]
        if (self.path != "/api/chat" or req["model"] != "k04-local" or
                messages[0]["content"] not in PROMPTS or messages[-1]["content"] not in SAMPLES):
            return self.send_error(400)
        index = PROMPTS.index(messages[0]["content"])
        sample = messages[-1]["content"]
        # One unchanged control, one partial improvement and one remaining omission.
        text = sample if SAMPLES.index(sample) <= index else " ".join(sample.split()[:index + 1])
        body = json.dumps(dict(model=req["model"], message=dict(role="assistant", content=text),
                               done=True, prompt_eval_count=24 + index * 4, eval_count=len(text))).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


@contextmanager
def serve(handler, port=0):
    with ThreadingHTTPServer((HOST, port), handler) as server:
        thread = Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            yield server.server_port
        finally:
            server.shutdown()
            thread.join()


def check(condition):
    if not condition:
        raise ValueError("Inconsistent K04 evidence")


def align(run, receipt, rows):
    check(all(run[k] == v for k, v in DATA.items()))
    check(run["bindingRevision"] == int(receipt["bindingRevision"]) and
          run["contractHash"] == receipt["contractHash"] and run["status"] == "SUCCEEDED")
    check(run["totalCases"] == len(rows) == len(CASES))
    rows = sorted(rows, key=lambda r: r["ordinal"])
    for i, row in enumerate(rows):
        check(row["ordinal"] == i + 1 and row["expectedOutput"] == CASES[i]["expectedOutput"])
    ids = [r["caseId"] for r in rows]
    check(all(ids) and len(set(ids)) == len(ids))
    return rows


class Comparison:
    def __init__(self, token):
        self.token = token
        self.entries = []
        self.lock = Lock()
        dataset = self.api(201, ADMIN + "/evaluations/datasets", dict(datasetKey=DATA["datasetKey"], cases=CASES))
        check(dataset["revision"] == 1 and dataset["caseCount"] == len(CASES))
        for i, prompt in enumerate(PROMPTS):
            config = dict(textModel="@k04", extractionModel="local-deterministic", systemPrompt=prompt,
                          maximumOutputTokens=256, budgetLimit=50000000, dailyBudgetLimit=100000000,
                          timeoutSeconds=60)
            if i == 0:
                config["expectedRevision"] = 1
            receipt = self.api(200, VERSION + ("/candidates" if i else "/activate"), config)
            run = self.api(202, RUNS, dict(DATA, bindingRevision=receipt["bindingRevision"], timeoutSeconds=90))
            path = RUNS + "/" + run["evaluationRunId"]
            deadline = time.monotonic() + 60
            while run["status"] in ("QUEUED", "RUNNING") and time.monotonic() < deadline:
                time.sleep(.15)
                run = self.api(200, path)
            if run["status"] != "SUCCEEDED":
                raise RuntimeError((run["status"], run.get("errorCode")))
            self.entries.append((receipt, path))

    def api(self, status, path, data=None, code=None):
        return fixture.call(status, path, self.token(SCOPE), "POST" if data else "GET", data, code)

    def snapshot(self):
        history = self.api(200, CAP + "/bindings")
        check(history["historyComplete"])
        current = history["current"]
        bindings = [current, *history["history"]]
        versions = []
        for i, (receipt, path) in enumerate(self.entries):
            binding, = [b for b in bindings if b["version"] == 1 and
                        b["bindingRevision"] == str(receipt["bindingRevision"])]
            run = self.api(200, path)
            check(binding["contractHash"] == receipt["contractHash"] and
                  path == RUNS + "/" + run["evaluationRunId"])
            rows = align(run, binding, self.api(200, path + "/results"))
            versions.append(dict(prompt=PROMPTS[i], binding=binding, run=run, rows=rows))
        for version in versions[1:]:
            check([r["caseId"] for r in version["rows"]] == [r["caseId"] for r in versions[0]["rows"]])
        return dict(versions=versions, samples=SAMPLES, current=current,
                    timeline=sorted([b for b in bindings if b["status"] != "CANDIDATE"], key=lambda b: b["revision"]))

    def act(self, req):
        state = self.snapshot()
        i = req["index"]
        check(type(i) is int and 0 <= i < len(self.entries))
        version = state["versions"][i]
        run, current = version["run"], state["current"]
        check(req["revision"] == current["revision"] and req["run"] == run["evaluationRunId"])
        action = req["action"]
        base = state["versions"][0]["binding"]
        if action == "review":
            row, = [r for r in version["rows"] if r["caseId"] == req["caseId"]]
            reason = req["reason"].strip()
            check(not row.get("review") and row.get("output") and req["verdict"] in ("ACCEPT", "REJECT")
                  and 0 < len(reason) <= 1000)
            self.api(204, self.entries[i][1] + "/results/" + row["caseId"] + "/review",
                     dict(verdict=req["verdict"], reason=reason))
        elif action == "promote":
            check(i and base == current and version["binding"]["status"] == "CANDIDATE" and run["eligible"])
            self.api(200, VERSION + "/promote", dict(expectedCurrentRevision=current["revision"],
                     candidateBindingRevision=run["bindingRevision"], evaluationRunId=run["evaluationRunId"]))
        elif action == "rollback":
            check(i and version["binding"] == current and base["status"] == "SUPERSEDED")
            self.api(200, VERSION + "/rollback", dict(expectedCurrentRevision=current["revision"],
                     targetBindingRevision=int(base["bindingRevision"])))
        else:
            raise ValueError()


def verify_api(comp):
    state = comp.snapshot()
    versions = state["versions"]
    check([v["run"]["passedCases"] for v in versions] == [1, 2, 3])
    check([v["run"]["eligible"] for v in versions] == [False, False, True])
    for v in versions:
        for r in v["rows"]:
            u = r["usage"]
            check(u["costStatus"] == "ESTIMATED" and u["costMicrounits"] > 0)
    results = comp.entries[2][1] + "/results"
    review = results + "/" + versions[2]["rows"][0]["caseId"] + "/review"
    fixture.call(401, results)
    for token in [comp.token("runs.read"), comp.token(SCOPE, "product-b")]:
        fixture.call(403, results, token)
        fixture.call(403, review, token, "POST", dict(verdict="ACCEPT", reason="synthetic"))
        fixture.call(403, CAP + "/bindings", token)
    fixture.call(404, results.replace("product-a", "product-b"), comp.token(SCOPE, "product-b"))
    fixture.call(404, results, comp.token(SCOPE, tenant=fixture.OTHER))
    for i in (1, 2):
        payload = dict(expectedCurrentRevision=state["current"]["revision"],
                       candidateBindingRevision=versions[1]["run"]["bindingRevision"],
                       evaluationRunId=versions[i]["run"]["evaluationRunId"])
        comp.api(409, VERSION + "/promote", payload, "EVALUATION_GATE_FAILED")
    payload["candidateBindingRevision"] = versions[2]["run"]["bindingRevision"]
    fixture.call(403, VERSION + "/promote", comp.token("runs.read"), "POST", payload)
    comp.api(409, VERSION + "/promote", dict(payload, expectedCurrentRevision=1), "BINDING_REVISION_CONFLICT")
    fixture.call(403, VERSION + "/rollback", comp.token("runs.read"), "POST",
                 dict(expectedCurrentRevision=state["current"]["revision"], targetBindingRevision=1))
    check(comp.snapshot() == state)
    print("PASS · 1/3 → 2/3 → 3/3 · estimated costs · 401/403/404 · failed/mismatched/stale 409", flush=True)
    return state


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--inspect", action="store_true")
    args = parser.parse_args()
    if not __debug__:
        raise RuntimeError("Enable Python assertions")
    for port in (fixture.API_PORT, fixture.DB_PORT, 18404):
        with socket.socket() as sock:
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            sock.bind((HOST, port))
    with tempfile.TemporaryDirectory(prefix="k04-", dir="/tmp") as directory, serve(LocalModel) as port:
        state = Path(directory)
        with fixture.database(state) as (env, seed), fixture.issuer() as (url, token):
            deployment = dict(provider="ollama", url=f"http://{HOST}:{port}", model="k04-local",
                              grants=[fixture.TENANT + "/product-a"])
            env.update(PLATFORM_RUNTIME_WORKER_ENABLED="true", PLATFORM_WORKER_POLL_INTERVAL="PT0.1S",
                       PLATFORM_BILLING_MODEL_RATES="@k04=1000000/2000000",
                       SPRING_APPLICATION_JSON=json.dumps({"platform": {"routing": {"deployments": {"k04": deployment}}}}))
            with fixture.app(state, env, "jwt", url):
                seed()
                comp = Comparison(token)
                before = verify_api(comp)
                run_ui(comp, before, args.inspect, state)


def ui_handler(comp, key):
    from f01 import Handler

    class Page(Handler):
        def do_GET(self):
            if self.headers.get("Host") != ORIGIN[7:] or self.headers.get("Origin", ORIGIN) != ORIGIN:
                return self.respond(403, {})
            assets = {"/": ("index.html", "text/html"), "/style.css": ("style.css", "text/css"),
                      "/compare.js": ("compare.js", "text/javascript")}
            if self.command == "GET" and self.path in assets:
                name, mime = assets[self.path]
                return self.respond(200, (HERE / name).read_bytes(), mime)
            if self.path != "/comparison" or self.command not in ("GET", "POST"):
                return self.respond(404, {})
            if not secrets.compare_digest(self.headers.get("Authorization", "").encode(), b"Bearer " + key.encode()):
                return self.respond(403, {})
            try:
                with comp.lock:
                    if self.command == "POST":
                        size = int(self.headers.get("Content-Length", "0"))
                        if (self.headers.get("Origin") != ORIGIN or not 0 < size <= 8192
                                or self.headers.get_content_type() != "application/json"):
                            return self.respond(403, {})
                        comp.act(json.loads(self.rfile.read(size)))
                    result = comp.snapshot()
            except (ValueError, KeyError, TypeError, AssertionError, AttributeError, RecursionError, URLError, OSError):
                return self.respond(409, {})
            self.respond(200, result)

        do_POST = do_DELETE = do_PUT = do_GET

    return Page


def run_ui(comp, before, inspect, state):
    out = fixture.ROOT / "target/k04"
    out.mkdir(exist_ok=True, parents=True)
    key = secrets.token_urlsafe(32)
    with serve(ui_handler(comp, key), 18404):
        subprocess.run(["node", HERE / "smoke.cjs", out, ORIGIN, "inspect" if inspect else "test"],
                       env={**os.environ, "NODE_PATH": str(out / "node_modules"), "K04_SESSION": key}, check=True)
    if inspect:
        return
    after = comp.snapshot()
    base, failed, passed = after["versions"]
    real = after["current"]
    check(real["revision"] == before["current"]["revision"] + 2 and
          real["contractHash"] == base["binding"]["contractHash"] and
          real["bindingRevision"] != base["binding"]["bindingRevision"])
    check(failed["binding"]["status"] == "CANDIDATE" and passed["binding"]["status"] == "SUPERSEDED")
    check(failed["rows"][2]["review"]["verdict"] == "REJECT" and passed["rows"][2]["review"]["verdict"] == "ACCEPT")
    comp.api(409, comp.entries[2][1] + "/results/" + passed["rows"][2]["caseId"] + "/review",
             dict(verdict="REJECT", reason="repeat"), "REVIEW_UNAVAILABLE")
    sql = """select json_build_object('action', action, 'detail', detail)
             from platform_audit_events where application_id = 'product-a'
             and action in ('BINDING_PROMOTED','BINDING_ROLLED_BACK') order by action"""
    lines = subprocess.check_output(["psql", "-XAt", "-h", state, "-p", str(fixture.DB_PORT),
                                    "-U", "ai_platform_owner", "-d", "ai_platform", "-c", sql],
                                    env={"PATH": os.environ["PATH"]}, text=True)
    audit = [json.loads(line) for line in lines.splitlines()]
    promote, rollback = audit
    check(promote["detail"]["evaluationRunId"] == passed["run"]["evaluationRunId"] and
          promote["detail"]["candidateBindingRevision"] == passed["run"]["bindingRevision"] and
          rollback["detail"]["targetBindingRevision"] == base["run"]["bindingRevision"])
    (out / "receipts.json").write_text(json.dumps(dict(before=before, after=after, audit=audit),
                                                  ensure_ascii=False, indent=2) + "\n")
    print("PASS · review/duplicate 409 · promotion/rollback · restored hash · audit")


if __name__ == "__main__":
    main()
