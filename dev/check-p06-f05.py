"""Replay F05 on a disposable loopback database. No external API or database options."""
import argparse
import hashlib
from importlib import import_module
import json
import os
from pathlib import Path
import socket
import subprocess
import tempfile
import time
from urllib.request import Request

p = import_module("check-p02")
BASE = "/api/v1/apps/product-a/"
ADMIN = BASE + "admin/knowledge/"
WRITE = ADMIN + "orders-demo/upload-tasks"
READ = BASE + "knowledge/orders-demo/"
BAD = "this is not a PDF"
TEXT = "星河门店配送时效为三个工作日。F05_SYNTHETIC_ONLY"
FAIL = "Upload failure state could not be persisted"
JAR = p.ROOT / "target/ai-capability-platform-0.4.0-beta.3.jar"


def upload(name, mime, value):
    body = ('--F05\r\nContent-Disposition: form-data; name="sourceKey"\r\n\r\n' + name +
            '\r\n--F05\r\nContent-Disposition: form-data; name="restricted"\r\n\r\ntrue'
            '\r\n--F05\r\nContent-Disposition: form-data; name="file"; filename="' + name +
            '"\r\nContent-Type: ' + mime + '\r\n\r\n' + value + '\r\n--F05--\r\n')
    request = Request(f"http://{p.HOST}:{p.API_PORT}" + WRITE, body.encode(),
                      {"Content-Type": "multipart/form-data; boundary=F05", "Idempotency-Key": "f05-" + name})
    with p.HTTP.open(request, timeout=10) as response:
        task = json.load(response)
        assert response.status == 202 and task["status"] == "QUEUED"
        return task


def get(task):
    return p.call(200, READ + "upload-tasks/" + task["taskId"])


def change(task, action):
    return p.call(200, WRITE + "/" + task["taskId"] + "/" + action, None, "POST", {})


def query(state, sql):
    return subprocess.check_output(
        ["psql", "-XAt", "-v", "ON_ERROR_STOP=1", "-h", str(state), "-p", str(p.DB_PORT),
         "-U", "ai_platform_owner", "-d", "ai_platform", "-c", sql],
        env={"PATH": os.environ["PATH"]}, text=True).strip()


def counts(state, expected):
    values = query(state, "select " + ",".join("(select count(*) from " + name + ")" for name in (
        "knowledge_documents", "knowledge_document_revisions", "knowledge_chunks",
        "knowledge_index_documents", "knowledge_document_object_links")))
    assert values == "|".join([str(expected)] * 5), values
    assert len(p.call(200, READ + "documents")) == expected
    return values


def terminal(state, task, expected):
    start = time.monotonic()
    while time.monotonic() - start < 20:
        result = get(task)
        if result["status"] not in ("RUNNING", "QUEUED"):
            break
        time.sleep(.15)
    assert result["status"] == expected, result["status"]
    assert result["taskId"] == task["taskId"] and result["inputObjectId"] == task["inputObjectId"]
    assert result["attempts"] == 1 and result["completedAt"]
    if expected == "FAILED":
        assert result["errorCode"] == "INVALID_KNOWLEDGE_FILE" and not result["retryable"]
        assert not result.get("documentId") and not result.get("documentRevision")
    else:
        assert result["documentId"] and result["documentRevision"] == 1 and not result.get("errorCode")
    assert get(task) == result
    return {k: result.get(k) for k in ("status", "attempts", "errorCode", "completedAt", "documentId")} | {
        "seconds": round(time.monotonic() - start, 2)}


def exercise(state, log):
    p.call(201, ADMIN + "spaces", None, "POST", {"spaceKey": "orders-demo"})
    broken = upload("malformed.pdf", "application/pdf", BAD)
    report = {"pdfTask": broken["taskId"]}

    report["first"] = terminal(state, broken, "FAILED")
    report["afterFailure"] = counts(state, 0)
    retry = change(broken, "retry")
    assert retry["taskId"] == broken["taskId"] and retry["status"] == "QUEUED"
    assert retry["attempts"] == 0 and not retry.get("completedAt") and not retry.get("errorCode")
    report["second"] = terminal(state, broken, "FAILED")
    assert report["second"]["completedAt"] != report["first"]["completedAt"]
    report["afterRetry"] = counts(state, 0)
    text = upload("delivery.txt", "text/plain", TEXT)
    report["textTask"] = text["taskId"]
    assert change(text, "cancel")["status"] == get(text)["status"] == "CANCELLED"
    report["afterCancel"] = counts(state, 0)
    again = change(text, "retry")
    assert again["taskId"] == text["taskId"] and again["status"] == "QUEUED"
    report["text"] = terminal(state, text, "SUCCEEDED")
    report["finalCounts"] = counts(state, 1)
    assert p.call(200, READ + "documents")[0]["documentId"] == report["text"]["documentId"]
    assert get(broken)["status"] == "FAILED"
    report["leases"] = query(state, "select status, lease_epoch, attempts, lease_owner is null, "
                             "lease_expires_at is null, completed_at is not null "
                             "from knowledge_upload_tasks order by status").splitlines()
    assert len(report["leases"]) == 2 and all(line.endswith("|1|t|t|t") for line in report["leases"])
    assert FAIL not in log.read_text()
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serve", action="store_true", help="Disposable F05 backend on port 18583")
    args = parser.parse_args()
    digest = hashlib.sha256(JAR.read_bytes()).hexdigest()
    with socket.socket() as api, socket.socket() as db:
        api.bind((p.HOST, 18583 if args.serve else 0))
        db.bind((p.HOST, 0))
        p.API_PORT, p.DB_PORT = api.getsockname()[1], db.getsockname()[1]
    with tempfile.TemporaryDirectory(prefix="p06-f05-", dir="/tmp") as folder:
        state = Path(folder)
        log = state / "api-development.log"
        with p.database(state) as (env, _):
            env.update(PLATFORM_INGESTION_ENABLED="true", PLATFORM_RUNTIME_WORKER_ENABLED="true",
                       PLATFORM_WORKER_POLL_INTERVAL="PT4S", PLATFORM_KNOWLEDGE_SCAN_MODE="disabled")
            with p.app(state, env, "development"):
                if args.serve:
                    print(f"F05 synthetic fixture http://{p.HOST}:{p.API_PORT} JAR {digest}", flush=True)
                    try:
                        while True:
                            time.sleep(1)
                    except KeyboardInterrupt:
                        return
                report = exercise(state, log)
        for path in (log, state / "postgres.log"):
            data = path.read_text()
            assert all(x not in data for x in (BAD, "F05_SYNTHETIC_ONLY", "星河门店", "Caused by:", "\n\tat "))
        print(json.dumps({"jarSHA256": digest, **report, "sanitized": True}, indent=2))


if __name__ == "__main__":
    if not __debug__:
        raise SystemExit("Requires assertions")
    main()
