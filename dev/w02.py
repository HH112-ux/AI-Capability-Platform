"""Offline W02 harness. Reuse P02's ephemeral database, issuer and loopback API."""
import argparse
import copy
import fcntl
import importlib
import json
import os
import signal
import sys
import socket
import subprocess
import tempfile
import time
import uuid
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import Request

fixture = importlib.import_module("check-p02")
base = fixture.ROOT
out = base / "target/w02"
identities = out / "identities.json"
definition = json.loads((base / "docs/w02-contract.md").read_text().split("```json")[1].split("```")[0])
prefix = "/api/v1/apps/product-a"
author = "capabilities.read workflows.manage workflows.read workflows.run tools.read tools.propose tools.execute runs.read"
review = "tools.review tools.read"
tokens = {}


def verify_migrations(target):
    versions = sql("""select string_agg(version, ',' order by installed_rank)
                      from flyway_schema_history where success and version is not null""")
    assert versions == ",".join(map(str, range(1, target + 1))), versions
    assert sql("select count(*) from flyway_schema_history where not success") == "0"
    print(f"PASS Flyway V1–V{target}", flush=True)


def upgrade_stages(env, issuer, start):
    for target in range(start + 1, 24):
        with fixture.app(state, dict(env, SPRING_FLYWAY_TARGET=str(target)), "jwt", issuer):
            verify_migrations(target)


def issue(sign):
    return {role: sign(scope, subject="w02-" + role)
            for role, scope in {"author": author, "reviewer": review, "outsider": review}.items()}


def call(path, body=None, role="author", status=200, key=None, method=None):
    headers = {"Authorization": "Bearer " + tokens[role], "Content-Type": "application/json"}
    if key:
        headers["Idempotency-Key"] = key
    req = Request(f"http://127.0.0.1:{fixture.API_PORT}{prefix}{path}",
                  None if body is None else json.dumps(body).encode(), headers, method=method)
    try:
        response = fixture.HTTP.open(req, timeout=10)
    except HTTPError as err:
        response = err
    with response:
        value = json.loads(response.read() or b"{}")
        assert response.status in (status if isinstance(status, tuple) else [status]), (path, response.status, value)
        return value


def sql(query):
    return subprocess.check_output(["psql", "-XAtq", "-v", "ON_ERROR_STOP=1", "-h", str(state),
                                    "-p", str(fixture.DB_PORT), "-U", "ai_platform_owner", "ai_platform"],
                                   input=query, text=True, env={"PATH": os.environ["PATH"]}).strip()


def seed():
    for name, effect in [("draft-review", "PROPOSAL"), ("draft-check", "READ_ONLY")]:
        call("/admin/tools", dict(toolKey=name, name=name, effect=effect, endpoint="stub://echo",
                                  inputSchema=definition["inputSchema"], outputSchema=definition["outputSchema"]),
             "admin", 201)
    sql("""
        insert into platform_workflow_tool_grants
          (tenant_id,application_id,workflow_key,step_key,tool_id,capability_id,capability_version,
           submitter,reviewer,target)
        select tenant_id,application_id,'order-draft','draft',tool_id,'text-generation',1,'w02-author',
               case when effect='PROPOSAL' then 'w02-reviewer' end,
               case when effect='PROPOSAL' then 'local-draft' end
        from platform_tools where application_id='product-a' and tool_key in ('draft-review','draft-check');
        """)
    assert sql("select count(*) from platform_workflow_tool_grants") == "2"


def wait(path, *statuses):
    deadline = time.monotonic() + 18
    while time.monotonic() < deadline:
        run = call(path)
        if run["status"] in statuses:
            return run
        if run.get("completedAt"):
            break
        time.sleep(.12)
    raise AssertionError(run)


def start(version):
    path = f"/workflows/order-draft/versions/{version}/runs"
    key = str(uuid.uuid4())
    body = {"input": {"text": "orderId: A12345"}}
    run = call(path, body, status=202, key=key)
    assert run["workflowRunId"] == call(path, body, status=202, key=key)["workflowRunId"]
    locator = "/workflows/runs/" + run["workflowRunId"]
    paused = wait(locator, "WAITING_APPROVAL")
    assert paused["currentStep"] == 1 and paused["stepResults"]["extract"]["fields"]["orderId"] == "A12345"
    assert len(call(locator + "/children")) == 1
    proposal = "/tools/proposals/" + paused["currentProposalId"]
    record = call(proposal, role="reviewer")
    assert record["input"] == {"text": "A12345"}
    return locator, proposal, dict(decision="APPROVED", requestHash=record["requestHash"])


def bindings(sign):
    for index in range(2):
        if index:
            time.sleep(1.05)
            previous = tokens["author"]
            tokens.update(issue(sign))
            assert tokens["author"] != previous
        available = {c["capabilityId"]: c for c in call("/capabilities")}
        for name in ("structured-extraction", "text-generation"):
            path = f"/capabilities/{name}/versions/1"
            assert available[name] == call(path)
            for role in ("reviewer", "outsider"):
                for endpoint in ("/capabilities", path):
                    denied = call(endpoint, role=role, status=403)
                    assert all(k not in json.dumps(denied) for k in ("capabilityId", "contractHash", "inputSchema"))
    print("PASS capabilities.read list/detail before and after rotation, reviewers denied", flush=True)


def assert_counts(path, expected, decided=None):
    run_id = str(uuid.UUID(path.rsplit("/", 1)[-1]))
    children = call(path + "/children")
    assert len(children) == expected and all(c["usage"]["providerAttempts"] == 1 for c in children)
    assert [c["stepKey"] for c in children] == ["extract", "draft"][:expected]
    audit = call(path + "/audit")
    decisions = [(a["action"], a["actor"]) for a in audit
                 if a["action"] in ("WORKFLOW_STEP_APPROVED", "WORKFLOW_STEP_REJECTED")]
    assert decisions == ([("WORKFLOW_STEP_" + decided, "w02-reviewer")] if decided else []), decisions
    assert sum(a["action"] == "WORKFLOW_CHILD_STARTED" for a in audit) == expected
    assert sql(f"""
        select count(*) from ai_runs where idempotency_key like 'workflow-{run_id}-%'
    """) == str(expected)
    assert sql(f"""
        select entry_type || ':' || count(*) from platform_budget_ledger join ai_runs using(run_id)
        where idempotency_key like 'workflow-{run_id}-%' group by entry_type order by entry_type
    """) == f"RESERVATION:{expected}\nSETTLEMENT:{expected}"
    assert sql(f"""
        select count(*) from platform_tool_proposals p join platform_audit_events a
        on a.resource_id=p.proposal_id::text and a.resource_type='TOOL_PROPOSAL'
        where p.workflow_run_id='{run_id}' and a.action in ('TOOL_PROPOSAL_APPROVED','TOOL_PROPOSAL_REJECTED')
    """) == ("1" if decided else "0")
    return children


def race(version, choices):
    path, proposal, approve = start(version)
    endpoint = proposal + "/decisions"
    call(proposal, role="other_app", status=403)
    call(proposal, role="outsider", status=403)
    call(endpoint, approve, "outsider", 403)
    call(endpoint, dict(approve, requestHash="0"*64), "reviewer", 409)
    assert not call("/tools/proposals", role="outsider")
    assert len(call("/tools/proposals", role="reviewer")) == 1
    call(path + "/children", role="peer", status=404)
    call(path + "/audit", role="peer", status=404)

    def decide(choice):
        return call(endpoint, dict(approve, decision=choice), "reviewer", (200, 409))

    with ThreadPoolExecutor(max_workers=20) as pool:
        receipts = list(pool.map(decide, choices))
    receipt = call(proposal, role="reviewer")
    winner = receipt["status"]
    assert winner in choices
    for choice, response in zip(choices, receipts):
        if choice == winner:
            assert response == receipt
        else:
            assert response["code"] == "PROPOSAL_ALREADY_DECIDED"
    accepted = winner == "APPROVED"
    result = wait(path, "SUCCEEDED" if accepted else "FAILED")
    assert decide(winner) == receipt
    children = assert_counts(path, 2 if accepted else 1, winner)
    if accepted:
        assert result["output"]["text"].endswith("A12345")
    else:
        assert result["errorCode"] == "APPROVAL_REJECTED"
    print("PASS", len(choices), "decisions", sorted(set(choices)), winner, result["workflowRunId"],
          "children/reservations/settlements", len(children), "decision audits 1+1", flush=True)
    return path


def assess(path):
    dataset = dict(datasetKey="order-sample", description="Local order draft",
                   cases=[dict(input=dict(text="orderId: A12345", fields=definition["steps"][0]["inputTemplate"]["fields"]),
                               expectedOutput=dict(fields=dict(orderId="A12345"), validation=dict(valid=True, errors=[]))),
                          dict(input=dict(text="A12345"), expectedOutput=dict(text="离线模型桩已收到请求：A12345"))])
    call("/admin/evaluations/datasets", dataset, "admin", 201)
    endpoint = path + "/assessment/order-sample/1"
    call(endpoint, status=403)
    rows = call(endpoint, role="evaluator")
    assert len(rows) == 2 and all(row["quality"]["qualityPassed"] for row in rows), rows
    assert_counts(path, 2, "APPROVED")
    print("PASS ordered assessment", [row["quality"]["scorer"] for row in rows], flush=True)


def check():
    for ref in ("steps.draft.text", "steps.extract.fields.missing", "steps.extract.fields", "input.bad"):
        bad = copy.deepcopy(definition)
        bad["steps"][1]["inputTemplate"]["text"]["$from"] = ref
        call("/admin/workflows", bad, status=400)
    version = call("/admin/workflows", definition, status=201)["version"]
    assert version == 1
    call("/workflows/order-draft/versions/1/runs", {"input": {}}, status=422, key="invalid")
    call("/workflows/order-draft/versions/1/runs", {"input": {"text": "orderId: A12345"}},
         role="peer", status=403, key="invalid")
    call("/tools/draft-review/versions/1/proposals", {"target": "local-draft", "input": {"text": "test"}},
         status=403, key="direct")
    call("/tools/draft-check/versions/1/invocations", {"input": {"text": "test"}}, status=403, key="direct")
    path = race(version, ["APPROVED"] * 40)
    assess(path)
    read = copy.deepcopy(definition)
    read["steps"][1]["readTool"] = dict(toolKey="draft-check", toolVersion=1)
    assert call("/admin/workflows", read, status=201)["version"] == 2
    assert "readTool" not in call("/workflows/order-draft/versions/1")["steps"][1]
    ungated = copy.deepcopy(read)
    del ungated["steps"][1]["approval"]
    call("/admin/workflows", ungated, status=400)
    checked = race(2, ["APPROVED"] * 8)
    rows = [a for a in call(checked + "/audit") if a["action"] == "WORKFLOW_READ_COMPLETED"]
    assert len(rows) == 1 and rows[0]["detail"]["stepKey"] == "draft"
    assert call("/tools/invocations/" + rows[0]["detail"]["invocationId"])["status"] == "SUCCEEDED"
    assert sql("select count(*) from platform_tool_invocations where status='SUCCEEDED'") == "1"
    race(2, ["REJECTED"] * 8)
    assert sql("select count(*) from platform_tool_invocations") == "1"
    race(version, ["APPROVED", "REJECTED"] * 20)
    race(version, ["REJECTED", "APPROVED"] * 20)


def blocked():
    path, proposal, approve = start(1)
    call(path, method="DELETE")
    assert wait(path, "CANCELLED")["errorCode"] == "WORKFLOW_CANCELLED"
    call(proposal + "/decisions", approve, "reviewer", 409)
    assert_counts(path, 1)

    short = copy.deepcopy(definition)
    short["steps"][1]["approval"]["ttlSeconds"] = 2
    version = call("/admin/workflows", short, status=201)["version"]
    path, proposal, approve = start(version)
    assert wait(path, "TIMED_OUT")["errorCode"] == "APPROVAL_EXPIRED"
    call(proposal + "/decisions", approve, "reviewer", 409)
    assert_counts(path, 1)

    path, proposal, approve = start(2)
    sql("update platform_workflow_tool_grants set enabled=false where reviewer is null")
    call(proposal + "/decisions", approve, "reviewer", 403)
    sql("update platform_workflow_tool_grants set enabled=(reviewer is null)")
    call(proposal + "/decisions", approve, "reviewer", 403)
    assert not call("/tools/proposals", role="reviewer")
    call(path, method="DELETE")
    assert_counts(path, 1)
    sql("update platform_workflow_tool_grants set enabled=true")
    print("PASS cancel, timeout, grant revoked before decision", flush=True)

    # Keep admitted work in the queue until the test changes the authorization state.
    sql("""
        create function w02_hold() returns trigger language plpgsql as $$
        begin
            if old.status='WAITING_APPROVAL' and new.status='QUEUED' then
                new.next_poll_at := clock_timestamp() + interval '1 minute';
            end if;
            return new;
        end $$;
        create trigger w02_delay before update on platform_workflow_runs
            for each row execute function w02_hold();
    """)
    for change, restore in [
        ("update platform_workflow_tool_grants set enabled=false where reviewer is not null",
         "update platform_workflow_tool_grants set enabled=true"),
        ("update platform_workflow_tool_grants set enabled=false where reviewer is null",
         "update platform_workflow_tool_grants set enabled=true"),
        ("update application_capability_bindings set status='DISABLED' where application_id='product-a' "
         "and capability_id='text-generation' and version=1",
         "update application_capability_bindings set status='ACTIVE' where application_id='product-a' "
         "and capability_id='text-generation' and version=1")
    ]:
        path, proposal, approve = start(2)
        call(proposal + "/decisions", approve, "reviewer")
        assert call(path)["status"] == "QUEUED"
        sql(change + "; update platform_workflow_runs set next_poll_at=clock_timestamp() where status='QUEUED'")
        stopped = wait(path, "FAILED")
        assert stopped["errorCode"] == "RESOURCE_FORBIDDEN", stopped
        assert_counts(path, 1, "APPROVED")
        sql(restore)
    print("PASS approval grant, read grant and pinned binding revoked before resumption", flush=True)

    queued, proposal, approve = start(2)
    call(proposal + "/decisions", approve, "reviewer")
    pending, other, decision = start(1)
    disabled, _, _ = start(1)
    call("/admin/access/subjects/w02-reviewer", dict(blocked=True, reason="local revocation test"),
         "admin", method="PUT")
    call(other + "/decisions", decision, "reviewer", 403)
    call(pending, method="DELETE")
    assert_counts(pending, 1)
    sql("update platform_workflow_runs set next_poll_at=clock_timestamp() where status='QUEUED'")
    assert wait(queued, "FAILED")["errorCode"] == "SUBJECT_ACCESS_REVOKED"
    assert_counts(queued, 1, "APPROVED")
    call("/admin/tools/draft-review/versions/1", role="admin", method="DELETE", status=204)
    assert wait(disabled, "FAILED")["errorCode"] == "APPROVAL_TOOL_DISABLED"
    assert_counts(disabled, 1)
    assert sql("select count(*) from platform_tool_invocations") == "1"
    print("PASS reviewer revoked before decision and after approval, disabled tool, no further read", flush=True)


def main():
    global state
    parser = argparse.ArgumentParser()
    parser.add_argument("--check", action="store_true")
    parser.add_argument("--upgrade", action="store_true")
    args = parser.parse_args()
    assert __debug__
    lock = (out / ("check.lock" if args.check else "fixture.lock")).open("a")
    fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
    if not args.check:
        identities.unlink(missing_ok=True)
    fixture.API_PORT = int(os.getenv("W02_PORT", "18082"))
    if args.check:
        with socket.socket() as sock:
            sock.bind((fixture.HOST, 0))
            fixture.API_PORT = sock.getsockname()[1]
    with socket.socket() as sock:
        sock.bind((fixture.HOST, 0))
        fixture.DB_PORT = sock.getsockname()[1]
    with tempfile.TemporaryDirectory(prefix="w02-", dir="/tmp") as temp:
        state = Path(temp)
        with fixture.database(state) as (env, _), fixture.issuer() as (issuer, sign):
            try:
                if args.upgrade:
                    with fixture.app(state, dict(env, SPRING_FLYWAY_TARGET="21"), "jwt", issuer):
                        verify_migrations(21)
                        sql("""
                            insert into platform_workflows(tenant_id,application_id,workflow_key,version,name,
                                                          input_schema,output_schema,created_by)
                            select tenant_id,'product-a','legacy-order',1,'Legacy',input_schema,output_schema,'w02-author'
                              from capability_releases where capability_id='text-generation' and version=1;
                            insert into platform_workflow_steps(workflow_id,tenant_id,application_id,ordinal,
                                   step_key,capability_id,capability_version,binding_revision,input_template)
                            select workflow_id,tenant_id,application_id,1,'legacy','text-generation',1,1,
                                   '{"text":{"$from":"input.text"}}' from platform_workflows where workflow_key='legacy-order';
                        """)
                        print("V21 ready with published workflow", flush=True)
                    upgrade_stages(env, issuer, 21)
                env.update(PLATFORM_RUNTIME_WORKER_ENABLED="true", PLATFORM_WORKER_POLL_INTERVAL="PT0.2S",
                           PLATFORM_WORKFLOW_POLL_INTERVAL_MILLISECONDS="200",
                           PLATFORM_WORKFLOW_RETRY_DELAY_MILLISECONDS=(
                               "800" if not args.check and os.getenv("W03_CANVAS_SMOKE") == "1" else "200"))
                with fixture.app(state, env, "jwt", issuer):
                    verify_migrations(24)
                    tokens.update(issue(sign), admin=sign("tools.manage tools.read platform.catalog.manage platform.access.manage",
                                                          subject="w02-admin"))
                    if args.upgrade:
                        step = call("/workflows/legacy-order/versions/1")["steps"][0]
                        assert step["stepKey"] == "legacy" and step["inputTemplate"] == {"text": {"$from": "input.text"}}
                        assert "readTool" not in step
                        assert sql("select count(*) from platform_workflow_tool_grants") == "0"
                    seed()
                    if args.check:
                        tokens.update(peer=sign(author, subject="w02-peer"),
                                      other_app=sign(review, app="product-b", subject="w02-reviewer"),
                                      evaluator=sign(author + " platform.catalog.manage", subject="w02-author"))
                        bindings(sign)
                        check()
                        blocked()
                        assert "ERROR:" not in (state / "postgres.log").read_text()
                        assert " ERROR " not in (state / "api-jwt.log").read_text()
                        print("PASS no PostgreSQL or API errors", flush=True)
                        return
                    print(f"W02 http://127.0.0.1:{fixture.API_PORT} · {identities}", flush=True)
                    while True:
                        tmp = identities.with_suffix(".tmp")
                        tmp.write_text(json.dumps(issue(sign)))
                        tmp.replace(identities)
                        time.sleep(120)
            finally:
                if not args.check:
                    identities.unlink(missing_ok=True)
                if args.check:
                    errors = [line for line in (state / "postgres.log").read_text().splitlines()
                              if "ERROR:" in line or "waits for" in line]
                    (out / "db-errors.log").write_text("\n".join(errors))
                log = (state / "api-jwt.log").read_text()
                assert not any(secret in log for secret in [*tokens.values(), env["SPRING_DATASOURCE_PASSWORD"],
                                                           env["SPRING_FLYWAY_PASSWORD"], "Bearer "])
                (out / ("check-api.log" if args.check else "api.log")).write_text(log)


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(0))
    main()
