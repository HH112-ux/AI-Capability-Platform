"""Synthetic PCM fixture with a loopback JWT issuer and a disposable PostgreSQL cluster."""
import argparse
import hashlib
import io
import json
import signal
import sys
import tempfile
import time
import uuid
import wave
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import Request
from unittest.mock import patch

import w02
from w02 import call, fixture, sql, tokens
from w04 import port

admin = "/admin/knowledge/tones"
runs = "/capabilities/audio-segments/versions/1/runs"
permissions = "knowledge.read runs.create runs.read"


def audio():
    buffer = io.BytesIO()
    with wave.open(buffer, "wb") as stream:
        stream.setparams((1, 2, 8000, 0, "NONE", ""))
        stream.writeframes(bytes(16000) + b"\0\x80\0\x00" * 1000)
    return buffer.getvalue()


def upload(data, mime="audio/wav", filename="test.wav", status=201, role="admin"):
    marker = uuid.uuid4().hex
    body = (f'--{marker}\r\nContent-Disposition: form-data; name="file"; filename="{filename}"\r\n'
            f'Content-Type: {mime}\r\n\r\n').encode() + data + f"\r\n--{marker}--\r\n".encode()
    req = Request(f"http://127.0.0.1:{fixture.API_PORT}{w02.prefix}{admin}/audio", body,
                  {"Content-Type": "multipart/form-data; boundary=" + marker, "Authorization": "Bearer " + tokens[role]})
    try:
        response = fixture.HTTP.open(req, timeout=10)
    except HTTPError as err:
        response = err
    with response:
        result = json.load(response)
        assert response.status == status, (response.status, result)
        return result


def publish():
    schemas = fixture.ROOT / "src/main/resources/contracts"
    release = call("/admin/capabilities/releases", dict(
        kind="AUDIO_SEGMENTS", executionPlan=dict(executor="audio-segments", executorVersion=1),
        inputSchema=(schemas / "audio-segments-input.json").read_text(),
        outputSchema=(schemas / "audio-segments-output.json").read_text()), "admin", 201)
    assert release["version"] == 1
    binding = call("/admin/apps/product-a/capabilities/audio-segments/versions/1/activate", dict(
        textModel="local-deterministic", extractionModel="local-deterministic", systemPrompt="Offline signal check",
        maximumOutputTokens=32, budgetLimit=1000000, dailyBudgetLimit=10000000, timeoutSeconds=15,
        expectedRevision=0), "admin")
    assert binding["status"] == "ACTIVE"


def revoke_queued():
    publish()
    sample = upload(audio())
    acl = admin + "/documents/" + sample["documentId"] + "/acl"
    call(acl, dict(applicationWide=False, readers=["x02-user"]), "admin", 204, method="PUT")
    run = call(runs, dict(input=dict(objectId=sample["objectId"]), mode="ASYNC"),
               status=202, key=str(uuid.uuid4()))
    assert run["status"] == "QUEUED"
    call(acl, dict(applicationWide=False, readers=[]), "admin", 204, method="PUT")
    return run["runId"]


def check(queued):
    deadline = time.monotonic() + 12
    while sql(f"select status from ai_runs where run_id='{queued}'") != "FAILED":
        assert time.monotonic() < deadline
        time.sleep(.1)
    assert sql(f"""select count(*) from ai_runs where run_id='{queued}' and output_json is null
                   and error_code='KNOWLEDGE_FILE_NOT_FOUND'""") == "1"
    assert sql(f"select count(*) from platform_budget_ledger where run_id='{queued}' and entry_type='SETTLEMENT' and amount=0") == "1"
    call("/runs/" + queued, status=404)
    print("PASS queued revocation before worker restart and reservation release", flush=True)
    data = audio()
    before = sql("select count(*) from platform_objects")
    for args in (dict(mime="audio/mpeg"), dict(filename="sample.mp3"), dict(filename="../test.wav")):
        assert upload(data, status=415, **args)["code"] == "UNSUPPORTED_AUDIO"
    for bad in (b"", b"fLaC" + data[4:], data[:-1], data + bytes(16), data[:20] + b"\3" + data[21:]):
        assert upload(bad, status=400)["code"] == "INVALID_WAV"
    assert upload(bytes(480045), status=413)["code"] == "AUDIO_TOO_LARGE"
    upload(data, status=403, role="author")
    assert sql("select count(*) from platform_objects") == before
    sample = upload(data)
    oid = sample["objectId"]
    path = "/audio/" + oid
    acl = admin + "/documents/" + sample["documentId"] + "/acl"
    original = "/knowledge/tones/documents/" + sample["documentId"] + "/file"
    assert sample == call(path, role="admin")
    assert sample["retention"] == "NO_AUTOMATIC_PURGE" and sample["committedAt"]
    assert sample["durationMs"] == 1250 and sample["bytes"] == len(data)
    assert sample["sha256"] == hashlib.sha256(data).hexdigest()
    assert sql(f"select count(*) from platform_audit_events where action='AUDIO_REGISTERED' and resource_id='{oid}'") == "1"
    body = dict(input=dict(objectId=oid), mode="ASYNC")
    call(path, status=404)
    call(runs, body, status=404, key=str(uuid.uuid4()))
    call(runs, dict(input=dict(objectId="bad")), status=422, key=str(uuid.uuid4()))
    assert sql("select count(*) from ai_runs where capability_id='audio-segments'") == "1"
    print("PASS MIME, name, header, size, permissions, no writes on rejection", flush=True)

    def readers(*subjects):
        call(acl, dict(applicationWide=False, readers=subjects), "admin", 204, method="PUT")

    readers("x02-user", "x02-admin")
    assert call(path) == sample
    with patch.object(w02, "prefix", "/api/v1/apps/product-b"):
        call(path, role="other", status=404)
    call(path, role="tenant", status=404)
    key = str(uuid.uuid4())
    rid = call(runs, body, status=202, key=key)["runId"]
    result = "/runs/" + rid
    run = w02.wait(result, "SUCCEEDED")
    assert call(runs, body, status=202, key=key)["runId"] == rid
    assert run["output"] == dict(objectId=oid, sha256=sample["sha256"], durationMs=1250,
                                 simulatedMicrounits=2, segments=[
        dict(startMs=0, endMs=1000, peak=0, label="SILENCE"),
        dict(startMs=1000, endMs=1250, peak=32768, label="SIGNAL")]), run
    usage = run["usage"]
    assert usage["costMicrounits"] == 2 and usage["costStatus"] == "UNKNOWN" and not usage["pricingConfigured"], usage
    assert sql(f"""select count(*) from platform_budget_ledger where run_id='{rid}'""") == "2"
    assert sql(f"""select amount from platform_budget_ledger where run_id='{rid}'
                   and entry_type='SETTLEMENT' and estimated""") == "2"
    assert sql(f"""select count(*) from platform_audit_events where resource_id='{rid}'
                   and action in ('RUN_ACCEPTED','RUN_COMPLETED')""") == "2"
    call(result, role="blind", status=403)
    call(result, role="tenant", status=404)
    with patch.object(w02, "prefix", "/api/v1/apps/product-b"):
        call(result, role="other", status=404)
    print("PASS object digest, time ranges, idempotency, budget, unknown price, audit, app and tenant", rid, flush=True)

    def hidden():
        for route in (path, original, result, result + "/events"):
            call(route, status=404)
        assert call("/runs") == []
        call(runs, body, status=404, key=key)

    readers("x02-admin")
    hidden()
    readers("x02-user", "x02-admin")
    assert call(result)["output"] == run["output"]
    call(admin + "/documents/" + sample["sourceKey"], role="admin", method="DELETE", status=204)
    hidden()
    call(admin + "/documents", dict(sourceKey=sample["sourceKey"], title="Replacement",
                                     content="Synthetic replacement text"), "admin")
    call(result, status=404)
    call(path, status=404)
    # Corrupt only the disposable fixture. The storage service must reject it before dispatch.
    damaged = upload(data)
    damaged_id = damaged["objectId"]
    sql(f"update platform_object_bytes set object_bytes=set_byte(object_bytes, 50, 1) where object_id='{damaged_id}'")
    broken = call(runs, dict(input=dict(objectId=damaged_id)), "admin", (200, 202), str(uuid.uuid4()))
    deadline = time.monotonic() + 10
    while broken["status"] != "FAILED":
        assert time.monotonic() < deadline
        time.sleep(.1)
        broken = call("/runs/" + broken["runId"], role="admin")
    assert broken["errorCode"] == "OBJECT_INTEGRITY" and not broken.get("output")
    print("PASS replacement cannot revive old run and corrupt object fails integrity check", flush=True)
    second = upload(data)
    readers_path = admin + "/documents/" + second["documentId"] + "/acl"
    call(readers_path, dict(applicationWide=False, readers=["x02-user"]), "admin", 204, method="PUT")
    next_id = call(runs, dict(input=dict(objectId=second["objectId"]), mode="ASYNC"),
                   status=202, key=str(uuid.uuid4()))["runId"]
    w02.wait("/runs/" + next_id, "SUCCEEDED")
    call("/admin/access/subjects/x02-user", dict(blocked=True, reason="synthetic"), "admin", method="PUT")
    call("/runs/" + next_id, status=403)
    call("/audio/" + second["objectId"], status=403)
    print("PASS ACL revoke, regrant, logical delete, original, history, SSE, replay and subject revoke", flush=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--upgrade-from", type=Path, help="V24 joint candidate workspace")
    args = parser.parse_args()
    assert __debug__
    fixture.API_PORT, fixture.DB_PORT = port(), port()
    with tempfile.TemporaryDirectory(prefix="x02-", dir="/tmp") as tmp:
        state = w02.state = Path(tmp)
        with fixture.database(state) as (env, seed), fixture.issuer() as (issuer, sign):
            tokens.update(admin=sign(permissions + " knowledge.manage platform.catalog.manage platform.access.manage",
                                     subject="x02-admin"), author=sign(permissions, subject="x02-user"),
                          blind=sign("runs.read", subject="x02-user"),
                          other=sign(permissions, app="product-b", subject="x02-user"),
                          tenant=sign(permissions, tenant=fixture.OTHER, subject="x02-user"))
            def check_logs():
                log = (state / "api-jwt.log").read_text()
                assert not any(x in log for x in [*tokens.values(), env["SPRING_DATASOURCE_PASSWORD"],
                                                   env["SPRING_FLYWAY_PASSWORD"], "Bearer ", " ERROR "])
                assert "ERROR:" not in (state / "postgres.log").read_text()

            if args.upgrade_from:
                root = args.upgrade_from.resolve()
                jar = root / "target/ai-capability-platform-0.4.0-beta.3.jar"
                with jar.open("rb") as stream:
                    assert hashlib.file_digest(stream, "sha256").hexdigest() == (
                        "1fef43166dd936fe0fa0bfe23106f18ea5095fb34a59d9016ca0938857a8c2d8")
                with fixture.app(state, env, "jwt", issuer, jar=jar):
                    w02.verify_migrations(24)
                    space = call("/admin/knowledge/spaces", dict(spaceKey="tones"), "admin", 201)
                check_logs()
            with fixture.app(state, env, "jwt", issuer):
                w02.verify_migrations(24)
                if args.upgrade_from:
                    assert space in call("/knowledge/spaces", role="admin")
                    print("PASS retained V24 space", flush=True)
                else:
                    call("/admin/knowledge/spaces", dict(spaceKey="tones"), "admin", 201)
                seed()
                queued = revoke_queued()
            check_logs()
            with fixture.app(state, dict(env, PLATFORM_RUNTIME_WORKER_ENABLED="true"), "jwt", issuer):
                check(queued)
            check_logs()
    print("PASS logs and cleanup")


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(0))
    main()
