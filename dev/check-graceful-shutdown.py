#!/usr/bin/env python3
"""Exercise a real Worker SIGTERM drain with disposable Compose resources.

The synthetic model lives in the Worker network namespace and never leaves the
disposable project. It holds one Run open across lease renewals, then completes
it while the Worker is stopping. A second queued Run must not be claimed until
a restarted Worker is running.
"""
import json
import os
import secrets
import subprocess
import sys
import tempfile
import textwrap
import time
import urllib.error
import urllib.request
import uuid
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SLOW_SECONDS = 15
LEASE_SECONDS = 6
LEASE_RENEW_SECONDS = 2

MOCK_MODEL = """
import json
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

class Handler(BaseHTTPRequestHandler):
    def do_POST(self):
        if self.path != "/api/chat":
            self.send_error(404)
            return
        length = int(self.headers.get("Content-Length", "0"))
        payload = json.loads(self.rfile.read(length))
        messages = payload.get("messages", [])
        prompt = messages[-1].get("content", "") if messages else ""
        slow = "drain-slow" in prompt
        label = "slow" if slow else "fast"
        print("model-request-start " + label, flush=True)
        if slow:
            time.sleep(SLOW_SECONDS)
        result = {"text": "completed " + ("during-drain" if slow else "after-restart")}
        body = json.dumps({
            "model": payload.get("model", "graceful-check"),
            "message": {"role": "assistant", "content": json.dumps(result)},
            "done": True,
            "prompt_eval_count": 9,
            "eval_count": 4,
        }).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        try:
            self.wfile.write(body)
        except BrokenPipeError:
            pass
        print("model-request-finish " + label, flush=True)

    def log_message(self, format, *args):
        return

print("model-ready", flush=True)
ThreadingHTTPServer(("0.0.0.0", 11434), Handler).serve_forever()
"""


def check(image, mock_image):
    project = "graceful-check-" + secrets.token_hex(6)
    env = {k: v for k, v in os.environ.items()
           if not k.startswith(("PLATFORM_", "COMPOSE_", "SPRING_", "POSTGRES_"))}
    for key in ("POSTGRES_PASSWORD", "PLATFORM_DATABASE_RUNTIME_PASSWORD",
                "PLATFORM_DATABASE_MIGRATOR_PASSWORD"):
        env[key] = secrets.token_hex(24)
    env["TEST_GRACEFUL_IMAGE"] = image
    env["TEST_MOCK_IMAGE"] = mock_image

    mock_source = textwrap.indent(MOCK_MODEL.strip().replace(
        "SLOW_SECONDS", str(SLOW_SECONDS)), "        ")
    override_text = f"""services:
  api:
    image: ${{TEST_GRACEFUL_IMAGE}}
    ports: !override ["127.0.0.1::8080"]
    environment:
      PLATFORM_MODEL_MODE: ollama
      PLATFORM_MODEL_NAME: graceful-check
  worker:
    image: ${{TEST_GRACEFUL_IMAGE}}
    environment:
      PLATFORM_MODEL_MODE: ollama
      PLATFORM_MODEL_NAME: graceful-check
      PLATFORM_RUNTIME_MAXIMUM_PARALLEL_RUNS: "1"
      PLATFORM_RUNTIME_LEASE_DURATION: PT{LEASE_SECONDS}S
      PLATFORM_RUNTIME_LEASE_RENEW_INTERVAL: PT{LEASE_RENEW_SECONDS}S
  shutdown-model:
    image: ${{TEST_MOCK_IMAGE}}
    network_mode: "service:worker"
    restart: "no"
    environment:
      PYTHONUNBUFFERED: "1"
    command:
      - python
      - -c
      - |
{mock_source}
  postgres:
    ports: !reset []
"""

    with tempfile.TemporaryDirectory() as folder:
        override = Path(folder) / "check.yaml"
        override.write_text(override_text)

        def compose_command(*args):
            return ["docker", "compose", "--env-file", os.devnull, "-p", project,
                    "-f", "compose.yaml", "-f", str(override), *args]

        def compose(*args):
            completed = subprocess.run(compose_command(*args), cwd=ROOT, env=env,
                                       text=True, stdout=subprocess.PIPE,
                                       stderr=subprocess.STDOUT, check=False)
            if completed.returncode != 0:
                tail = completed.stdout[-3000:]
                raise RuntimeError(f"docker compose {args[0]} failed ({completed.returncode}): {tail}")
            return completed.stdout.strip()

        def inspect(container_id, expression):
            return subprocess.check_output(
                ["docker", "inspect", "--format", expression, container_id],
                text=True).strip()

        def container_logs(container_id):
            return subprocess.check_output(
                ["docker", "logs", container_id], text=True, stderr=subprocess.STDOUT)

        def wait_for(description, probe, timeout, interval=0.25):
            deadline = time.monotonic() + timeout
            failure = None
            while time.monotonic() < deadline:
                try:
                    value = probe()
                    if value:
                        return value
                except (RuntimeError, subprocess.CalledProcessError,
                        urllib.error.URLError, ConnectionError) as error:
                    failure = error
                time.sleep(interval)
            raise RuntimeError(f"Timed out waiting for {description}: {failure}")

        try:
            compose("up", "--no-build", "--pull", "never", "--wait", "api", "worker")
            compose("up", "--no-build", "--pull", "never", "-d", "shutdown-model")
            address = compose("port", "api", "8080")
            if not address.startswith("127.0.0.1:"):
                raise RuntimeError("Test API must be loopback only")
            base = "http://" + address

            def request(path, expected, body=None, headers=None, timeout=30):
                request_headers = {"Content-Type": "application/json"} if body is not None else {}
                request_headers.update(headers or {})
                req = urllib.request.Request(base + path, data=body, headers=request_headers)
                try:
                    response = urllib.request.urlopen(req, timeout=timeout)
                except urllib.error.HTTPError as error:
                    response = error
                with response:
                    raw = response.read()
                    result = json.loads(raw) if raw else {}
                    if response.status != expected:
                        detail = result.get("code") or result.get("detail") or result
                        raise RuntimeError((path, response.status, detail))
                    return result

            wait_for("API health", lambda: request("/actuator/health", 200)["status"] == "UP", 90, 0.5)

            def sql(statement):
                output = compose(
                    "exec", "-T", "postgres", "psql", "-X", "-q", "-U", "ai_platform_owner",
                    "-d", "ai_platform", "-At", "-F", "|", "-c", statement)
                return [line.split("|") for line in output.splitlines() if line]

            def run_row(run_id):
                safe_id = str(uuid.UUID(run_id))
                rows = sql(
                    "SELECT r.status, coalesce(r.lease_owner, ''), r.lease_epoch, "
                    "coalesce(extract(epoch FROM r.lease_expires_at)::text, ''), "
                    "extract(epoch FROM clock_timestamp())::text, "
                    "(SELECT count(*) FROM ai_run_attempts a WHERE a.run_id = r.run_id), "
                    "coalesce((SELECT string_agg(a.status, ',' ORDER BY a.attempt_number) "
                    "FROM ai_run_attempts a WHERE a.run_id = r.run_id), ''), "
                    "coalesce((SELECT w.status FROM ai_work_items w WHERE w.run_id = r.run_id), ''), "
                    "coalesce((SELECT e.actor FROM platform_audit_events e "
                    "WHERE e.resource_type = 'RUN' AND e.action = 'RUN_COMPLETED' "
                    "AND e.resource_id = r.run_id::text ORDER BY e.audit_id DESC LIMIT 1), '') "
                    f"FROM ai_runs r WHERE r.run_id = '{safe_id}'")
                if len(rows) != 1 or len(rows[0]) != 9:
                    raise RuntimeError(f"Expected one run row for {run_id}, found {rows!r}")
                row = rows[0]
                return {
                    "status": row[0],
                    "lease_owner": row[1],
                    "lease_epoch": int(row[2]),
                    "lease_expires": float(row[3]) if row[3] else 0.0,
                    "db_now": float(row[4]),
                    "attempts": int(row[5]),
                    "attempt_statuses": row[6],
                    "work_status": row[7],
                    "completed_by": row[8],
                }

            worker_id = compose("ps", "-q", "worker")
            model_id = wait_for("synthetic model container", lambda: compose("ps", "-q", "shutdown-model"), 15)
            if not worker_id or not model_id:
                raise RuntimeError("Worker or synthetic model container is missing")
            wait_for("synthetic model readiness",
                     lambda: container_logs(model_id).count("model-ready") == 1, 20)

            app = "/api/v1/apps/product-a/"
            binding = {
                "textModel": "graceful-check",
                "extractionModel": "graceful-check",
                "systemPrompt": "Return a concise status for graceful shutdown verification.",
                "maximumOutputTokens": 128,
                "budgetLimit": 1_000_000,
                "dailyBudgetLimit": 1_000_000,
                "timeoutSeconds": 60,
                "expectedRevision": 1,
            }
            request(app + "admin/apps/product-a/capabilities/text-generation/versions/1/activate",
                    200, json.dumps(binding).encode())

            def submit(idempotency_key, text):
                body = json.dumps({"input": {"text": text}, "mode": "ASYNC"}).encode()
                receipt = request(app + "capabilities/text-generation/versions/1/runs", 202, body,
                                  headers={"Idempotency-Key": idempotency_key})
                return receipt["runId"]

            draining_id = submit("graceful-drain", "drain-slow")
            wait_for("slow model request",
                     lambda: container_logs(model_id).count("model-request-start slow") == 1, 30)
            initial = wait_for(
                "submitted attempt",
                lambda: (lambda row: row if row["status"] == "RUNNING"
                         and "SUBMITTED" in row["attempt_statuses"].split(",") else None)(run_row(draining_id)),
                10)

            if not 0 < initial["lease_expires"] - initial["db_now"] <= LEASE_SECONDS + 0.1:
                raise RuntimeError("Worker did not bind the requested short lease")
            queued_id = submit("graceful-queued", "after-restart")
            queued = run_row(queued_id)
            if (queued["status"] != "QUEUED" or queued["attempts"] != 0
                    or queued["work_status"] != "READY"):
                raise RuntimeError(f"Second Run should be queued and unclaimed: {queued!r}")

            stop_process = subprocess.Popen(
                compose_command("stop", "-t", "45", "worker"), cwd=ROOT, env=env,
                text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
            signal_at = time.monotonic()

            renewed = None
            renewal_deadline = signal_at + LEASE_SECONDS + 2
            while time.monotonic() < renewal_deadline:
                if stop_process.poll() is not None:
                    output = stop_process.stdout.read() if stop_process.stdout else ""
                    raise RuntimeError("Worker exited before lease renewal during drain: " + output[-2000:])
                current = run_row(draining_id)
                if (current["status"] == "RUNNING"
                        and current["lease_expires"] > initial["lease_expires"] + 0.25
                        and current["lease_expires"] > current["db_now"] + 1):
                    renewed = current
                    break
                time.sleep(0.25)
            if renewed is None:
                raise RuntimeError("Lease did not renew while the in-flight Run drained")

            queued_during_drain = run_row(queued_id)
            if (queued_during_drain["status"] != "QUEUED"
                    or queued_during_drain["attempts"] != 0
                    or queued_during_drain["work_status"] != "READY"):
                raise RuntimeError(f"Worker claimed a queued Run while shutting down: {queued_during_drain!r}")

            stop_output, _ = stop_process.communicate(timeout=45)
            stop_elapsed = time.monotonic() - signal_at
            if stop_process.returncode != 0:
                raise RuntimeError(f"Worker stop failed ({stop_process.returncode}): {stop_output[-3000:]}")
            exit_code = int(inspect(worker_id, "{{.State.ExitCode}}"))
            # A JVM that completes its shutdown hooks after SIGTERM reports 143.
            # A forced kill would report 137 and would fail the drain assertions.
            if exit_code not in (0, 143):
                raise RuntimeError(f"Worker exited with unexpected signal status {exit_code}")
            if stop_elapsed >= 30:
                raise RuntimeError(f"Worker took {stop_elapsed:.1f}s to drain, exceeding the 30s window")

            completed = request(app + f"runs/{draining_id}", 200)
            if completed["status"] != "SUCCEEDED" or completed["output"]["text"] != "completed during-drain":
                raise RuntimeError(f"In-flight Run did not complete during drain: {completed!r}")
            after_stop_queued = request(app + f"runs/{queued_id}", 200)
            if after_stop_queued["status"] != "QUEUED":
                raise RuntimeError(f"Queued Run changed state during shutdown: {after_stop_queued!r}")
            drained_row = run_row(draining_id)
            if drained_row["attempts"] != 1 or drained_row["attempt_statuses"] != "SUCCEEDED":
                raise RuntimeError(f"In-flight Run was attempted more than once: {drained_row!r}")
            stopped_queued_row = run_row(queued_id)
            if stopped_queued_row["attempts"] != 0 or stopped_queued_row["attempt_statuses"]:
                raise RuntimeError(f"Queued Run has an attempt after shutdown: {stopped_queued_row!r}")

            compose("stop", "-t", "5", "shutdown-model")
            compose("start", "worker")
            compose("start", "shutdown-model")
            wait_for("restarted synthetic model",
                     lambda: container_logs(model_id).count("model-ready") == 2, 20)
            restarted = wait_for(
                "queued Run completion after restart",
                lambda: (lambda row: row if row["status"] == "SUCCEEDED" else None)(
                    request(app + f"runs/{queued_id}", 200)),
                60, 0.5)
            if restarted["output"]["text"] != "completed after-restart":
                raise RuntimeError(f"Restarted Worker returned an unexpected output: {restarted!r}")

            rows = {run_id: run_row(run_id) for run_id in (draining_id, queued_id)}
            if any(row["attempts"] != 1 or row["attempt_statuses"] != "SUCCEEDED" for row in rows.values()):
                raise RuntimeError(f"Expected exactly one successful attempt per Run: {rows!r}")
            if rows[draining_id]["completed_by"] != initial["lease_owner"]:
                raise RuntimeError("In-flight Run was not completed by the draining Worker")
            if (not rows[queued_id]["completed_by"]
                    or rows[draining_id]["completed_by"] == rows[queued_id]["completed_by"]):
                raise RuntimeError("Restarted Worker did not acquire the queued Run with a new lease owner")

            logs = container_logs(model_id)
            if logs.count("model-request-start slow") != 1 or logs.count("model-request-start fast") != 1:
                raise RuntimeError("Synthetic model observed duplicate or missing requests")

            print(
                "Verified real SIGTERM drain: "
                f"in-flight Run succeeded in {stop_elapsed:.1f}s with SIGTERM exit status {exit_code}, "
                f"lease advanced from {initial['lease_expires']:.3f} to {renewed['lease_expires']:.3f}, "
                "queued Run stayed unclaimed until a new Worker acquired it once."
            )
        finally:
            cleanup = subprocess.run(
                compose_command("down", "--volumes", "--remove-orphans", "--timeout", "8"),
                cwd=ROOT, env=env, text=True, stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT, check=False)
            if cleanup.returncode != 0:
                print("Cleanup warning: " + cleanup.stdout[-2000:], file=sys.stderr)


if __name__ == "__main__":
    if len(sys.argv) > 3:
        raise SystemExit("Usage: dev/check-graceful-shutdown.py [platform-image] [mock-image]")
    check(sys.argv[1] if len(sys.argv) >= 2 else "ai-capability-platform-api:latest",
          sys.argv[2] if len(sys.argv) == 3 else "python:3.12-slim")
