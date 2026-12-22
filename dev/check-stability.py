#!/usr/bin/env python3
"""Run mixed traffic and destructive drills ONLY inside a fresh local Compose project."""
import argparse
import collections
import concurrent.futures as futures
import contextlib
import datetime
import hashlib
import http.client
import json
import math
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys
import tempfile
import threading
import time
import uuid

ROOT = Path(__file__).resolve().parents[1]
APP = "/api/v1/apps/product-a/"
CAP = "capabilities/text-generation/versions/1/"
MODEL = "stability-model"
BACKUP = "stability-fallback"
SAMPLE = "Refund policy allows returns for fourteen days."
OVERLAY = """
x-role: &role
  PLATFORM_MODEL_MODE: ollama
  PLATFORM_MODEL_NAME: stability-model
  PLATFORM_MODEL_FALLBACK_NAME: stability-fallback
  PLATFORM_MODEL_RETRY_ATTEMPTS: "1"
  PLATFORM_MODEL_RETRY_BACKOFF: 100ms
  PLATFORM_MODEL_REQUESTTIMEOUT: PT8S
  PLATFORM_MODEL_MAXIMUMCONCURRENTREQUESTS: "1"
  PLATFORM_BILLING_MODEL_RATES: "stability-model=0/0;stability-fallback=0/0"
  PLATFORM_KNOWLEDGE_EMBEDDING_MODE: stub
  PLATFORM_WORKER_HEARTBEAT_INTERVAL: PT1S
  PLATFORM_WORKER_STALE_THRESHOLD: PT5S
  PLATFORM_METRICS_REFRESH_INTERVAL: PT1S
  PLATFORM_DATABASE_POOL_SIZE: "4"
  SPRING_DATASOURCE_HIKARI_CONNECTIONTIMEOUT: "2500"
  SPRING_DATASOURCE_HIKARI_VALIDATIONTIMEOUT: "1000"
  JAVA_TOOL_OPTIONS: "-XX:ActiveProcessorCount=2 -Xms32m -Xmx160m -XX:+UseSerialGC -XX:TieredStopAtLevel=1"
services:
  api:
    image: ${STABILITY_IMAGE}
    restart: "no"
    ports: !override ["127.0.0.1::8080"]
    environment:
      <<: *role
      PLATFORM_RUNTIME_WORKER_ENABLED: "false"
  worker:
    image: ${STABILITY_IMAGE}
    restart: "no"
    environment:
      <<: *role
      PLATFORM_RUNTIME_MAXIMUM_PARALLEL_RUNS: "2"
      PLATFORM_RUNTIME_LEASEDURATION: PT6S
      PLATFORM_RUNTIME_LEASERENEWINTERVAL: PT2S
      PLATFORM_WORKER_POLL_INTERVAL: PT0.05S
  postgres:
    restart: "no"
    ports: !reset []
    volumes: !reset []
  parser:
    image: ${STABILITY_IMAGE}
    restart: "no"
"""

# Only the worker sharing this network namespace can reach the fake upstream.
# Log a fixed case label and monotonic clock, never a prompt or HTTP headers.
UPSTREAM = """
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json, time
class Handler(BaseHTTPRequestHandler):
    attempts = 0
    def log_message(self, *args): pass
    def do_POST(self):
        data = json.loads(self.rfile.read(int(self.headers['Content-Length'])))
        case = data['messages'][-1]['content']
        if case not in ('fault', 'hold', 'takeover', 'duplicate'): case = 'normal'
        primary = data['model'] == 'stability-model'
        if case != 'normal':
            print(case, 'primary' if primary else 'backup', time.monotonic(), flush=True)
        if case == 'fault' and primary:
            Handler.attempts += 1
            if Handler.attempts == 1:
                self.send_response(429)
                self.send_header('Retry-After','1')
                self.end_headers()
                return
            time.sleep(11)
        time.sleep(30 if case == 'hold' else 0.075)
        result = json.dumps({'text':'verified'})
        body = json.dumps({'model':data['model'],'message':{'role':'assistant','content':result},
                           'done':True,'prompt_eval_count':7,'eval_count':3}).encode()
        self.send_response(200)
        self.send_header('Content-Type','application/json')
        self.send_header('Content-Length',str(len(body)))
        self.end_headers()
        try: self.wfile.write(body)
        except OSError: pass
httpd = ThreadingHTTPServer(('127.0.0.1',11434),Handler)
print('ready', flush=True)
httpd.serve_forever()
"""


class Failure(Exception):
    """Messages must use only constants or validated numeric observations."""


def require(condition, label):
    if not condition:
        raise Failure(label)


def wait(label, check, timeout=30):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        try:
            result = check()
            if result:
                return result
        except (OSError, http.client.HTTPException):
            pass
        time.sleep(0.1)
    raise Failure("timeout_" + label)


def ms(start):
    return round((time.monotonic() - start) * 1000, 3)


def distribution(values):
    ordered = sorted(values)
    if not ordered:
        return {"samples": 0}
    return {"samples": len(ordered), "max": round(ordered[-1], 3),
            **{f"p{p}": round(ordered[math.ceil(len(ordered) * p / 100) - 1], 3)
               for p in (50, 95, 99)}}


def metric(payload, name, *labels):
    for line in payload.splitlines():
        if line.split("{")[0].split(" ")[0] == name and all(tag in line for tag in labels):
            return float(line.split()[1])
    raise Failure("missing_" + name)


def memory_mib(value):
    match = re.fullmatch(r"([\d.]+)\s*(B|KiB|MiB|GiB|TiB)", value.partition("/")[0].strip())
    require(match, "docker_memory_unit")
    return float(match[1]) * 1024 ** (["B", "KiB", "MiB", "GiB", "TiB"].index(match[2]) - 2)


class Stack:
    def __init__(self, image, override):
        self.project = "stability-" + secrets.token_hex(6)
        self.env = {k: v for k, v in os.environ.items()
                    if k in ("HOME", "PATH", "DOCKER_HOST", "DOCKER_CONTEXT", "DOCKER_CONFIG", "TMPDIR")}
        self.env["STABILITY_IMAGE"] = image
        for k in ("POSTGRES_PASSWORD", "PLATFORM_DATABASE_RUNTIME_PASSWORD",
                  "PLATFORM_DATABASE_MIGRATOR_PASSWORD"):
            self.env[k] = secrets.token_hex(28)
        override.write_text(OVERLAY)
        self.compose_args = ["compose", "--env-file", os.devnull, "-p", self.project, "-f", "compose.yaml",
                             "-f", "compose.parser.yaml", "-f", str(override)]
        self.models = []
        self.ids = {}

    def docker(self, *args, timeout=100):
        command = ["docker", *args]
        result = subprocess.run(command, cwd=ROOT, env=self.env, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                text=True, timeout=timeout)
        require(result.returncode == 0, "docker_" + (args[len(self.compose_args)] if args[0] == "compose" else args[0]))
        return result.stdout.strip()

    def compose(self, *args):
        return self.docker(*self.compose_args, *args)

    def sql(self, query):
        return self.docker("exec", self.ids["postgres"], "psql", "-X", "-qAt", "-v", "ON_ERROR_STOP=1",
                           "-U", "ai_platform_owner", "-d", "ai_platform", "-c", query, timeout=15)

    def start(self, report):
        image = self.env["STABILITY_IMAGE"]
        identity = self.docker("image", "inspect", "--format", '{{.Id}} {{.Architecture}} '
                               '{{index .Config.Labels "org.opencontainers.image.revision"}}', image).split()
        require(len(identity) == 3 and re.fullmatch("[a-f0-9]{40}", identity[2]), "missing_revision_label")
        cpus, memory = self.docker("info", "--format", "{{.NCPU}} {{.MemTotal}}").split()
        report.update(imageId=identity[0], architecture=identity[1], revision=identity[2],
                      dockerCpus=int(cpus), dockerMemoryBytes=int(memory))
        self.compose("up", "--no-build", "--pull", "never", "--wait", "--wait-timeout", "75", "postgres")
        bootstrap = subprocess.run(["docker", *self.compose_args, "exec", "-T", "postgres", "sh", "-s"],
                                   cwd=ROOT, env=self.env, input=(ROOT / "dev/init-database.sh").read_bytes(),
                                   capture_output=True, timeout=15)
        require(bootstrap.returncode == 0, "role_setup")
        self.compose("up", "--no-build", "--pull", "never", "--wait", "--wait-timeout", "75",
                     "--scale", "worker=2", "api", "worker")
        address = self.compose("port", "api", "8080")
        require(re.fullmatch(r"127\.0\.0\.1:[0-9]+", address), "not_loopback")
        self.port = int(address.split(":")[1])
        self.ids = {name: self.compose("ps", "-q", name) for name in ("api", "postgres", "parser")}
        workers = self.compose("ps", "-q", "worker").splitlines()
        require(len(workers) == 2, "worker_scale")
        for n, worker in enumerate(workers):
            self.ids[f"worker{n}"] = worker
            model = self.docker("run", "--pull", "never", "-d", "--network", "container:" + worker,
                                "--read-only", "--user", "65534", "--cap-drop=ALL", "--memory=96m",
                                "--label", "drill=" + self.project, "python:3.12-slim", "python", "-B", "-c", UPSTREAM)
            self.models.append(model)
            wait("mock", lambda: "ready" in self.docker("logs", model), 15)
        for role, cid in self.ids.items():
            if role != "postgres":
                require(self.docker("inspect", "-f", "{{.Image}}", cid) == identity[0], "image_changed")
        wait("startup", lambda: self.raw("/actuator/health")[0] == 200, 90)
        wait("worker_heartbeat", lambda: metric(self.metrics(), "platform_worker_active", 'kind="run"') == 2)
        self.api("admin/apps/product-a/" + CAP + "activate", {
            "textModel": MODEL, "extractionModel": MODEL, "expectedRevision": 1, "maximumOutputTokens": 128,
            "systemPrompt": "Respond concisely.", "budgetLimit": 100000000, "dailyBudgetLimit": 100000000,
            "timeoutSeconds": 60})
        require(self.sql("SELECT max(version::int) FROM flyway_schema_history WHERE success") == "15", "flyway")
        report["postgresVersion"] = self.sql("SHOW server_version").split()[0]

    def cleanup(self):
        try:
            for model in self.models:
                self.docker("rm", "-f", model)
        finally:
            self.compose("down", "--volumes", "--remove-orphans", "--timeout", "6")
        for kind, label in (("container", "drill"), ("container", "com.docker.compose.project"),
                            ("network", "com.docker.compose.project"), ("volume", "com.docker.compose.project")):
            opts = ("-a",) if kind == "container" else ()
            require(not self.docker(kind, "ls", "-q", *opts, "--filter", f"label={label}={self.project}"),
                    "leaked_" + kind)

    def raw(self, path, data=None, headers=None, timeout=20):
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=timeout)
        try:
            conn.request("GET" if data is None else "POST", path, body=data, headers=headers or {})
            response = conn.getresponse()
            return response.status, response.read()
        finally:
            conn.close()

    def api(self, path, data=None, status=200, key=None, content_type="application/json"):
        headers = {"Content-Type": content_type}
        if key:
            headers["Idempotency-Key"] = key
        if data is not None and not isinstance(data, bytes):
            data = json.dumps(data).encode()
        actual, body = self.raw(APP + path, data, headers)
        require(actual == status, f"http_{actual}_expected_{status}")
        return json.loads(body)

    def metrics(self):
        status, data = self.raw("/actuator/prometheus", timeout=5)
        require(status == 200, "metrics_unavailable")
        return data.decode()

    def submit(self, case, key=None):
        receipt = self.api(CAP + "runs", {"mode": "ASYNC", "input": {"text": case}}, 202, key or case)
        return str(uuid.UUID(receipt["runId"]))

    def finish(self, run, unknown=False):
        def terminal():
            result = self.api("runs/" + run)
            return result if result["status"] not in ("RUNNING", "QUEUED") else None
        result = wait("run", terminal, 65)
        if unknown:
            require(result["status"] == "FAILED" and result["errorCode"] == "EXTERNAL_OUTCOME_UNKNOWN",
                    "submitted_replayed")
        else:
            require(result["status"] == "SUCCEEDED" and result["output"]["text"] == "verified", "bad_run")
        return result

    def upload(self, space, source, text, status=200):
        data = ('--check\r\nContent-Disposition: form-data; name="file"; filename="policy.md"'
                f'\r\nContent-Type: application/octet-stream\r\n\r\n{text}\r\n--check--\r\n')
        return self.api(f"admin/knowledge/{space}/files?sourceKey={source}", data.encode(), status,
                        content_type="multipart/form-data; boundary=check")

    def calls(self, case):
        return sorted((float(row.split()[2]), row.split()[1]) for model in self.models
                      for row in self.docker("logs", model).splitlines() if row.startswith(case + " "))

    def ledger(self, run, settlement="SETTLEMENT"):
        rows = self.sql(f"SELECT entry_type FROM platform_budget_ledger WHERE run_id='{uuid.UUID(run)}'")
        require(sorted(rows.splitlines()) == sorted(["RESERVATION", settlement]), "inconsistent_ledger")


def sample_api(stack):
    body = stack.metrics()
    gauges = {
        "poolActive": ("hikaricp_connections_active",),
        "poolMax": ("hikaricp_connections_max",),
        "poolPending": ("hikaricp_connections_pending",),
        "queue": ("platform_work_backlog", 'kind="run"', 'state="QUEUED"'),
        "oldestSeconds": ("platform_work_oldest_age_seconds", 'kind="run"', 'state="QUEUED"'),
        "expiredLeases": ("platform_work_expired_leases", 'kind="run"'),
        "activeWorkers": ("platform_worker_active", 'kind="run"'),
        "parserFree": ("knowledge_parser_available",),
        "metricsUp": ("platform_work_metrics_up",),
    }
    return {key: metric(body, *selector) for key, selector in gauges.items()}


def sample_docker(stack):
    by_id = {cid[:12]: role for role, cid in stack.ids.items()}
    rows = stack.docker("stats", "--no-stream", "--format", "{{.ID}}|{{.CPUPerc}}|{{.MemUsage}}",
                        *stack.ids.values(), timeout=15)
    result = {}
    for line in rows.splitlines():
        identifier, cpu, mem = line.split("|")
        label = by_id[identifier[:12]]
        result[label + "CpuPercent"] = float(cpu.rstrip("%"))
        result[label + "MemoryMiB"] = memory_mib(mem)
    require(len(result) == len(by_id) * 2, "incomplete_stats")
    return result


def summarize(samples, duration):
    values = [elapsed for elapsed, err in samples if not err]
    errors = collections.Counter(err for _, err in samples if err)
    return {"requests": len(samples), "successes": len(values), "errors": dict(errors),
            "errorRate": round(1 - len(values) / len(samples), 6) if samples else None,
            "successPerSecond": round(len(values) / duration, 3),
            "successLatencyMs": distribution(values)}


def mixed_load(stack, seconds, clients):
    def read():
        require(stack.api("capabilities"), "catalog_empty")

    def answer():
        result = stack.api("knowledge/ref/answers", {"question": "refund policy"})
        require(result["outcome"] == "COMPLETE" and result["citations"][0]["quote"] == SAMPLE
                and result["citations"][0]["sourceKey"] == "policy", "bad_citation")

    def search():
        hits = stack.api("knowledge/ref/search", {"query": "refund policy"})
        require(hits and hits[0]["text"] == SAMPLE, "bad_search")

    for space in ("ref", "lane0", "lane1", "fault"):
        stack.api("admin/knowledge/spaces", {"spaceKey": space}, 201)
    stack.upload("ref", "policy", SAMPLE)
    read()
    search()
    answer()
    stack.finish(stack.submit("warmup"))
    baseline = sample_api(stack)
    require(baseline["poolMax"] == 4 and baseline["activeWorkers"] == 2, "invalid_topology")
    samples = collections.defaultdict(list)
    gauges = collections.defaultdict(list)
    stop = threading.Event()
    lock = threading.Lock()

    def sample(callback, interval):
        while not stop.is_set():
            for k, v in callback(stack).items():
                gauges[k].append(v)
            stop.wait(interval)

    def measure(key, callback, *args):
        start = time.monotonic()
        error = ""
        try:
            return callback(*args)
        except Failure as exc:
            error = str(exc)
        except (OSError, http.client.HTTPException):
            error = "transport"
        finally:
            with lock:
                samples[key].append((ms(start), error))

    def load(kind, lane):
        gate.wait(timeout=10)
        count = 0
        while time.monotonic() < end:
            count += 1
            if kind == "run":
                start = time.monotonic()
                run = measure("accept", stack.submit, "normal", f"traffic-{lane}-{count}")
                if run:
                    success = measure("completion", stack.finish, run)
                    with lock:
                        samples["endToEnd"].append((ms(start), "" if success else "completion_failed"))
                else:
                    with lock:
                        samples["endToEnd"].append((ms(start), "accept_failed"))
            elif kind == "upload":
                measure("upload", stack.upload, "lane" + str(lane), "policy", f"New version {count}.")
            else:
                measure(kind, {"catalog": read, "search": search, "answer": answer}[kind])
                time.sleep(0.1)

    lanes = [("run", n) for n in range(clients)] + [("upload", 0), ("upload", 1),
                                                    ("catalog", 0), ("search", 0), ("answer", 0)]
    gate = threading.Barrier(len(lanes) + 1)
    with futures.ThreadPoolExecutor(max_workers=len(lanes) + 2) as executor:
        traffic = [executor.submit(load, *lane) for lane in lanes]
        monitors = [executor.submit(sample, sample_api, .5), executor.submit(sample, sample_docker, .5)]
        start = time.monotonic()
        end = start + seconds
        gate.wait(timeout=10)
        try:
            for future in traffic:
                future.result()
        finally:
            elapsed = time.monotonic() - start
            stop.set()
        for future in monitors:
            future.result()
    result = {key: summarize(rows, elapsed) for key, rows in samples.items()}
    dispatch = stack.sql("SELECT extract(epoch FROM r.started_at-w.available_at)*1000 FROM ai_runs r "
                         "JOIN ai_work_items w USING (run_id) WHERE r.idempotency_key LIKE 'traffic-%' "
                         "AND r.started_at IS NOT NULL")
    result["dispatchMs"] = distribution([float(row) for row in dispatch.splitlines()])
    worker_count = stack.sql("SELECT count(DISTINCT actor) FROM platform_audit_events e "
                             "JOIN ai_runs r ON e.resource_id=r.run_id::text WHERE e.action='RUN_COMPLETED' "
                             "AND r.idempotency_key LIKE 'traffic-%'")
    result["workersCompletingRuns"] = int(worker_count)
    result["elapsedSecondsWithDrain"] = round(elapsed, 3)
    result["resources"] = {key: distribution(data) for key, data in sorted(gauges.items())}
    return result


def check_load(load):
    for key in ("catalog", "accept", "completion", "endToEnd", "upload", "search", "answer"):
        require(load.get(key, {}).get("errorRate") == 0, "traffic_" + key)
    require(load["dispatchMs"]["samples"] == load["accept"]["requests"]
            == load["completion"]["successes"], "lost_runs")
    require(load["workersCompletingRuns"] == 2, "single_worker")
    require(load["resources"]["poolMax"]["max"] == 4 and load["resources"]["apiMemoryMiB"]["samples"],
            "missing_measurements")


def race(stack):
    gate = threading.Barrier(6)

    def request(_):
        gate.wait(timeout=5)
        return stack.submit("duplicate")
    with futures.ThreadPoolExecutor(max_workers=6) as executor:
        runs = list(executor.map(request, range(6)))
    require(len(set(runs)) == 1, "duplicate_receipts")
    run = runs[0]
    stack.finish(run)
    require(stack.submit("duplicate") == run, "terminal_replay")
    stack.api(CAP + "runs", {"mode": "ASYNC", "input": {"text": "changed"}}, 409, "duplicate")
    stack.ledger(run)
    require(stack.sql(f"SELECT string_agg(status, ',') FROM ai_run_attempts WHERE run_id='{run}'")
            == "SUCCEEDED" and len(stack.calls("duplicate")) == 1, "duplicate_execution")
    return {"concurrentSubmissions": len(runs), "distinctRuns": 1, "providerRequests": 1,
            "reservations": 1, "settlements": 1, "changedInputStatus": 409}


def model_fault(stack):
    start = time.monotonic()
    output = stack.finish(stack.submit("fault"))
    elapsed = ms(start)
    usage = output["usage"]
    require(usage["providerAttempts"] == 3 and usage["failedProviderAttempts"] == 2
            and usage["model"] == BACKUP and usage["fallbackUsed"] and usage["degraded"] and usage["estimated"]
            and usage["failureCodes"] == ["MODEL_HTTP_429", "MODEL_TIMEOUT"], "fallback_accounting")
    calls = stack.calls("fault")
    require([model for _, model in calls] == ["primary", "primary", "backup"], "fallback_order")
    retry = calls[1][0] - calls[0][0]
    timeout = calls[2][0] - calls[1][0]
    require(retry >= 1 and timeout >= 8, "insufficient_backoff")
    restored = stack.finish(stack.submit("restored"))
    require(restored["usage"]["model"] == MODEL and restored["usage"]["providerAttempts"] == 1,
            "model_not_recovered")
    return {"failureCodes": usage["failureCodes"], "attempts": 3, "retryAfterSeconds": 1,
            "retryDelayMs": round(retry * 1000, 3), "timeoutToFallbackMs": round(timeout * 1000, 3),
            "degradedRunMs": elapsed, "nextPrimarySuccess": True}


def parser_fault(stack):
    stack.docker("stop", "-t", "3", stack.ids["parser"])
    require(stack.upload("fault", "policy", SAMPLE, 503)["code"] == "PARSER_UNAVAILABLE", "parser_not_closed")
    require(not stack.api("knowledge/fault/documents") and stack.api("capabilities"), "parser_partial_write")
    start = time.monotonic()
    stack.docker("start", stack.ids["parser"])
    wait("parser", lambda: stack.docker("inspect", "-f", "{{.State.Health.Status}}",
                                      stack.ids["parser"]) == "healthy")
    stack.upload("fault", "policy", SAMPLE)
    require(stack.api("knowledge/fault/search", {"query": "refund"})[0]["text"] == SAMPLE, "parser_index")
    return {"uploadStatus": 503, "partialWrites": 0, "restartToSearchMs": ms(start)}


def pool_fault(stack):
    # Hold an exclusive lock for a bounded time only inside this empty test database.
    # Each request checks platform_subject_access_decisions before it can return.
    baseline = metric(stack.metrics(), "hikaricp_connections_timeout_total")
    table = "platform_subject_access_decisions"
    stack.docker("exec", "-d", stack.ids["postgres"], "psql", "-X", "-U", "ai_platform_owner",
                 "-d", "ai_platform", "-c", "BEGIN; SET LOCAL lock_timeout = '3s'; "
                 f"LOCK TABLE {table} IN ACCESS EXCLUSIVE MODE; SELECT pg_sleep(7); COMMIT")
    query = ("SELECT count(*) FROM pg_locks WHERE mode='AccessExclusiveLock' AND granted "
             f"AND relation='{table}'::regclass")
    wait("pool_fixture", lambda: stack.sql(query) == "1", 5)

    def competing():
        snapshot = sample_api(stack)
        return snapshot if snapshot["poolActive"] == snapshot["poolMax"] and snapshot["poolPending"] > 0 else None
    start = time.monotonic()
    with futures.ThreadPoolExecutor(max_workers=10) as executor:
        queued = [executor.submit(stack.raw, APP + "capabilities") for _ in range(10)]
        snapshot = wait("pool_contention", competing, 4)
        statuses = [f.result()[0] for f in queued]
    timed_out = metric(stack.metrics(), "hikaricp_connections_timeout_total") - baseline
    require(timed_out > 0 and any(500 <= code < 600 for code in statuses), "pool_timeout_unobserved")
    wait("unlock", lambda: stack.sql(query) == "0", 10)
    released = time.monotonic()
    wait("pool_recovery", lambda: stack.raw(APP + "capabilities")[0] == 200
         and sample_api(stack)["poolPending"] == 0)
    return {"active": snapshot["poolActive"], "pending": snapshot["poolPending"],
            "timeouts": timed_out, "responseCounts": dict(collections.Counter(statuses)),
            "probeCycleMs": ms(start), "unlockObservedToSuccessMs": ms(released)}


def database_fault(stack):
    require(stack.raw(APP + "capabilities")[0] == 200, "before_db_fault")
    stack.docker("stop", "-t", "10", stack.ids["postgres"])
    status = stack.raw(APP + "capabilities", timeout=10)[0]
    require(status >= 500, "db_outage_unobserved")
    wait("db_down", lambda: sample_api(stack)["metricsUp"] == 0)
    start = time.monotonic()
    stack.docker("start", stack.ids["postgres"])
    wait("db_recovery", lambda: stack.raw(APP + "capabilities", timeout=5)[0] == 200
         and sample_api(stack)["metricsUp"] == 1 and sample_api(stack)["activeWorkers"] == 2, 60)
    elapsed = ms(start)
    stack.finish(stack.submit("db-recovery"))
    return {"duringOutageStatus": status, "metricsUpTransition": [0, 1], "recoveredWorkers": 2,
            "restartToReadMs": elapsed, "restartToRunMs": ms(start)}


def takeover(stack):
    # Worker 0 can claim two jobs but has a single model slot. The first is
    # SUBMITTED and blocked in the model, the second stays PREPARED. Kill the
    # process only after the database confirms the two distinct states.
    victim, survivor = stack.ids["worker0"], stack.ids["worker1"]
    stack.docker("pause", survivor)
    try:
        held = stack.submit("hold")
        wait("submitted_model_request", lambda: stack.calls("hold"), 5)
        waiting = stack.submit("takeover")
        query = ("SELECT count(*) FROM ai_runs r JOIN ai_run_attempts a USING (run_id) "
                 f"WHERE r.status='RUNNING' AND r.lease_epoch=1 AND ((r.run_id='{held}' AND a.status='SUBMITTED') "
                 f"OR (r.run_id='{waiting}' AND a.status='PREPARED'))")
        wait("both_lease_states", lambda: stack.sql(query) == "2", 4)
        start = time.monotonic()
        stack.docker("kill", "--signal", "KILL", victim)
        require(stack.docker("inspect", "-f", "{{.State.ExitCode}}", victim) == "137", "kill_not_observed")
        expiry = stack.sql(f"SELECT extract(epoch FROM lease_expires_at) FROM ai_runs WHERE run_id='{waiting}'")
        require(re.fullmatch(r"[0-9]+\.[0-9]+", expiry), "lease_lost")
    finally:
        stack.docker("unpause", survivor)
    stack.finish(waiting)
    completed = ms(start)
    stack.finish(held, unknown=True)
    unknown = ms(start)
    # Both timestamps use PostgreSQL's clock. This avoids subtracting host time from guest time.
    lag = float(stack.sql("SELECT extract(epoch FROM max(created_at)) "
                          f"-{expiry} FROM ai_run_events WHERE run_id='{waiting}' AND event_type='started'"))
    require(lag >= 0, "takeover_before_expiry")
    actual = stack.sql("SELECT string_agg(status || ':' || lease_epoch::text, ',' ORDER BY attempt_number) "
                       f"FROM ai_run_attempts WHERE run_id='{waiting}'")
    require(actual == "INTERRUPTED:1,SUCCEEDED:2", "wrong_epoch_or_state")
    require(stack.sql(f"SELECT count(*) FROM ai_run_attempts WHERE run_id='{held}'") == "1", "replayed_unknown")
    require(len(stack.calls("takeover")) == 1 and len(stack.calls("hold")) == 1, "reissued_call")
    stack.ledger(held, "RECONCILIATION")
    stack.ledger(waiting)
    wait("dead_worker_not_detected", lambda: sample_api(stack)["activeWorkers"] == 1)
    require(stack.submit("hold") == held and stack.submit("takeover") == waiting, "post_crash_replay")
    return {"signal": "SIGKILL", "exitCode": 137, "leaseSeconds": 6, "preparedEpochs": [1, 2],
            "expiryToSecondStartMs": round(lag * 1000, 3), "killToSuccessMs": completed,
            "killToUnknownObservedMs": unknown, "submittedOutcome": "EXTERNAL_OUTCOME_UNKNOWN",
            "submittedReconciliations": 1, "submittedProviderCalls": 1, "preparedProviderCalls": 1}


def slo(load, recovery):
    # Architecture targets are design references. This protocol has no SSE
    # measurement, uses client round trips and only one takeover observation.
    def row(value, target, basis):
        return {"observedMs": value, "referenceMs": target, "atOrBelowReference": value <= target,
                "basis": basis}
    return {"accept": row(load["accept"]["successLatencyMs"]["p95"], 150, "client_round_trip_p95"),
            "dispatch": row(load["dispatchMs"]["p95"], 100, "db_ready_to_claim_p95"),
            "takeover": row(recovery["expiryToSecondStartMs"], 10000, "single_expiry_to_started_event"),
            "streaming": {"measured": False}}


def write_reports(folder, result):
    path = folder / "stability.json"
    path.write_text(json.dumps(result, ensure_ascii=False, indent=2, allow_nan=False) + "\n")
    lines = ["# RC1 隔离稳定性测量", "",
             f"本地演练结果 **{result['result']}**。仅使用合成负载，生产准入保持 **NO-GO**。", "",
             f"候选提交 `{result.get('revision', 'unknown')}`，镜像 ID `{result.get('imageId', 'unknown')}`。",
             f"测试持续负载计划 {result['seconds']} 秒，Run 客户端 {result['clients']} 个。",
             f"完整数据见 [stability.json](stability.json)，SHA-256 为 `{hashlib.sha256(path.read_bytes()).hexdigest()}`。", ""]
    if "failure" in result:
        lines += [f"失败阶段 `{result['phase']}`，错误分类 `{result['failure']}`。", ""]
    if "load" in result:
        lines += ["| 请求 | 次数 | 错误率 | 成功数/秒 | P50 ms | P95 ms | P99 ms |",
                  "|---|---:|---:|---:|---:|---:|---:|"]
        for key in ("catalog", "accept", "completion", "endToEnd", "search", "answer", "upload"):
            row = result["load"].get(key)
            if row:
                p = row["successLatencyMs"]
                lines += [f"| {key} | {row['requests']} | {row['errorRate']:.2%} | {row['successPerSecond']} | "
                          f"{p.get('p50','—')} | {p.get('p95','—')} | {p.get('p99','—')} |"]
        lines += ["", "## 持续负载资源采样", "", "| 指标 | 样本数 | P50 | 最大值 |", "|---|---:|---:|---:|"]
        for key, row in result["load"]["resources"].items():
            lines += [f"| {key} | {row['samples']} | {row['p50']} | {row['max']} |"]
    if "slo" in result:
        lines += ["", "## 本地 SLO 参考", "",
                  "异步受理含回环网络，调度从数据库就绪到首次领取。接管只测一次，流式转发未测。",
                  "本地观察不代表生产分位数或容量承诺。", "",
                  "| 路径 | 实测 ms | 设计参考 ms |", "|---|---:|---:|"]
        for key, row in result["slo"].items():
            if "observedMs" in row:
                lines += [f"| {key} | {row['observedMs']} | {row['referenceMs']} |"]
    (folder / "stability.md").write_text("\n".join(lines) + "\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--image", required=True, help="Already built local image with full OCI revision label")
    parser.add_argument("--seconds", type=int, default=60, help="Mixed load window before draining")
    parser.add_argument("--clients", type=int, default=4, help="Concurrent Run clients (1 to 16)")
    parser.add_argument("--output-dir", type=Path, required=True)
    args = parser.parse_args()
    if not (5 <= args.seconds <= 86400 and 1 <= args.clients <= 16):
        parser.error("--seconds must be 5..86400 and --clients must be 1..16")
    if not re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9./_:@-]*", args.image):
        parser.error("provide a local image tag or immutable reference")
    args.output_dir.mkdir(mode=0o700, parents=True, exist_ok=True)
    if any((args.output_dir / name).exists() for name in ("stability.json", "stability.md")):
        parser.error("use a fresh report directory")
    result = {"schemaVersion": 1, "classification": "local_synthetic", "productionReleaseAuthorized": False,
              "result": "FAIL", "phase": "startup", "clients": args.clients, "seconds": args.seconds,
              "startedAt": datetime.datetime.now(datetime.timezone.utc).isoformat(),
              "driverSha256": hashlib.sha256(Path(__file__).read_bytes()).hexdigest()}
    with tempfile.TemporaryDirectory() as tmp:
        stack = Stack(args.image, Path(tmp) / "inject.yaml")
        try:
            stack.start(result)
            for key, drill in (("race", race), ("load", lambda s: mixed_load(s, args.seconds, args.clients)),
                               ("model", model_fault), ("parser", parser_fault), ("pool", pool_fault),
                               ("database", database_fault), ("takeover", takeover)):
                result["phase"] = key
                print("Running", key, flush=True)
                result[key] = drill(stack)
                if key == "load":
                    check_load(result[key])
            result["slo"] = slo(result["load"], result["takeover"])
            result.update(result="PASS", phase="complete")
        except Exception as error:
            # Docker stderr and stack traces can include environment values.
            result["failure"] = str(error) if isinstance(error, Failure) else type(error).__name__
        finally:
            try:
                stack.cleanup()
                result["cleanedUp"] = True
            except Exception:
                result.update(result="FAIL", cleanedUp=False, cleanupProject=stack.project)
            result["finishedAt"] = datetime.datetime.now(datetime.timezone.utc).isoformat()
            write_reports(args.output_dir, result)
    print(result["result"], result["phase"], result.get("failure", ""), "cleanedUp", result["cleanedUp"])
    if not result["cleanedUp"]:
        print("Inspect temporary project", stack.project, file=sys.stderr)
    return int(result["result"] != "PASS")


if __name__ == "__main__":
    sys.exit(main())
