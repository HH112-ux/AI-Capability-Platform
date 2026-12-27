"""P06 synthetic JWT and revision checks. Only uses a private P02 fixture."""
from importlib import import_module
from pathlib import Path
import hashlib
import json
import socket
import tempfile
import time

p = import_module("check-p02")
call = p.call
APP = "p06-synthetic"
BASE = f"/api/v1/apps/{APP}"
ADMIN = f"/api/v1/apps/product-a/admin/apps/{APP}"
CAP = "/capabilities/text-generation/versions/1"
V1 = ADMIN + CAP
STUB = "local-deterministic"
BODY = dict(textModel=STUB, extractionModel=STUB, systemPrompt="P06 initial synthetic prompt",
            maximumOutputTokens=256, budgetLimit=50000000, dailyBudgetLimit=100000000, timeoutSeconds=60)


def port():
    with socket.socket() as sock:
        sock.bind((p.HOST, 0))
        return sock.getsockname()[1]


def verify(env, state, issuer, token):
    manager = token(p.MANAGE)
    catalog = token("platform.catalog.manage")
    user = token("runs.create runs.read capabilities.read", APP, subject="fixture-user")
    foreign = token("runs.create runs.read capabilities.read")
    register = p.A + "/" + APP
    runs = BASE + CAP + "/runs"
    receipts = []
    jobs = []

    def enqueue(receipt):
        descriptor = call(200, BASE + CAP, user)
        assert descriptor["contractHash"] == receipt["contractHash"]
        value = call(202, runs, user, "POST", p.RUN_BODY)
        jobs.append(BASE + "/runs/" + value["runId"])
        receipts.append(receipt)

    def snapshot(i):
        for _ in range(150):
            result = call(200, jobs[i], user)
            if result["status"] not in ("QUEUED", "RUNNING"):
                break
            time.sleep(.1)
        assert result["status"] == "SUCCEEDED" and result["validation"]["valid"]
        assert p.RUN_BODY["input"]["text"] in result["output"]["text"]
        for field in ("bindingRevision", "contractHash"):
            assert result[field] == receipts[i][field], field
        return result

    with p.app(state, env, "jwt", issuer):
        call(200, register, manager, "PUT", p.REGISTER)
        call(403, runs, user, "POST", p.RUN_BODY)
        call(200, register + "/status", manager, "PUT", {"active": True})
        assert any(m["reference"] == STUB for m in call(200, ADMIN + "/deployments", catalog))
        one = call(200, V1 + "/activate", catalog, "POST", dict(BODY, expectedRevision=0))
        call(403, runs, foreign, "POST", p.RUN_BODY)
        enqueue(one)
        assert call(200, jobs[0], user)["status"] == "QUEUED"
        change = dict(BODY, systemPrompt="P06 updated synthetic prompt", expectedRevision=1)
        two = call(200, V1 + "/activate", catalog, "POST", change)
        assert two["contractHash"] != one["contractHash"]
        call(409, V1 + "/activate", catalog, "POST", change, "BINDING_REVISION_CONFLICT")
        enqueue(two)
        call(403, jobs[0], foreign)
        call(404, jobs[0].replace(APP, "product-a"), foreign)
    worker = dict(env, PLATFORM_RUNTIME_WORKER_ENABLED="true", PLATFORM_WORKER_POLL_INTERVAL="PT0.1S")
    with p.app(state, worker, "jwt", issuer):
        old = [snapshot(0), snapshot(1)]
        three = call(200, V1 + "/rollback", catalog, "POST",
                     {"targetBindingRevision": 1, "expectedCurrentRevision": 2})
        assert three["contractHash"] == one["contractHash"]
        enqueue(three)
        restored = snapshot(2)
        assert old == [snapshot(0), snapshot(1)]
        assert [r["bindingRevision"] for r in receipts] == [1, 2, 3]
        call(200, register + "/status", manager, "PUT", {"active": False})
        call(403, runs, user, "POST", p.RUN_BODY)
        return [{k: row[k] for k in ("runId", "contractHash", "bindingRevision", "status")}
                for row in old + [restored]]


if __name__ == "__main__":
    if not __debug__:
        raise SystemExit("Requires assertions")
    p.API_PORT, p.DB_PORT = port(), port()
    assert p.API_PORT != p.DB_PORT
    jar = p.ROOT / "target/ai-capability-platform-0.4.0-beta.2.jar"
    with tempfile.TemporaryDirectory(prefix="p06-") as directory:
        root = Path(directory)
        with p.database(root) as (env, _), p.issuer() as (url, issue):
            results = verify(env, root, url, issue)
    print(json.dumps(dict(jarSHA256=hashlib.sha256(jar.read_bytes()).hexdigest(), runs=results,
                          foreignToken=403, crossApp=404, inactive=403, staleWrite=409,
                          queuedBeforeChange=True, snapshotsUnchangedAfterRollback=True), indent=2))
