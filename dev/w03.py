"""Offline graph checks. Delay only the test database's final two queue entries."""
import argparse
import json
import socket
import tempfile
import time
import uuid
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import w02
from w02 import call, fixture, sql, wait


def definition(limit=1000000000):
    plan = json.loads((fixture.ROOT / "dev/f01/graph.json").read_text())
    plan["graph"]["budgetLimit"] = limit
    return plan


def publish(plan):
    return call("/admin/workflows", plan, status=201)["version"]


def submit(version, kind="text"):
    path = f"/workflows/document-flow/versions/{version}/runs"
    key = str(uuid.uuid4())
    body = {"input": dict(kind=kind, text="keyword: Platform")}
    with ThreadPoolExecutor(max_workers=4) as pool:
        ids = set(pool.map(lambda _: call(path, body, status=202, key=key)["workflowRunId"], range(4)))
    assert len(ids) == 1
    call(path, {"input": dict(kind=kind, text="different")}, status=409, key=key)
    return "/workflows/runs/" + ids.pop()


def success(path, chosen):
    run = wait(path, "SUCCEEDED")
    children = call(path + "/children")
    assert [c["stepKey"] for c in children] == [chosen, "analysis", "summary", "keywords"]
    assert all(c["usage"]["providerAttempts"] == 1 for c in children)
    assert run["output"] == {c["stepKey"]: c["output"] for c in children[2:]}
    assert run["nodeStates"]["parse" if chosen == "ocr" else "ocr"]["status"] == "SKIPPED"
    audit = call(path + "/audit")
    assert sum(a["action"] == "WORKFLOW_CHILD_STARTED" for a in audit) == 4
    assert sum(a["action"] == "WORKFLOW_RUN_COMPLETED" for a in audit) == 1
    assert {a["detail"]["stepKey"] for a in audit if a["action"] == "WORKFLOW_NODE_CHANGED"} == set(run["nodeStates"])
    rid = uuid.UUID(run["workflowRunId"])
    assert sql(f"""select entry_type || ':' || count(*) from platform_budget_ledger join ai_runs using(run_id)
        where idempotency_key like 'workflow-{rid}-%' group by entry_type order by entry_type""") == "RESERVATION:4\nSETTLEMENT:4"
    print("PASS", chosen, rid, "4 attempts, reservations and settlements, 1 join", flush=True)
    return run


def pending(version):
    path = submit(version)
    for _ in range(90):
        run = call(path)
        if "summary" in run["nodeStates"]:
            children = call(path + "/children")
            assert len(children) == 4 and all(c["status"] == "QUEUED" for c in children[2:])
            return path, children[2]["runId"]
        time.sleep(.1)
    raise AssertionError(run)


def check(sign):
    w02.tokens.update(w02.issue(sign), peer=sign(w02.author, subject="peer"),
                      foreign=sign(w02.author, app="product-b", subject="w02-author"),
                      tenant=sign(w02.author, tenant=fixture.OTHER, subject="w02-author"),
                      owner=sign("runs.read runs.create", subject="w02-author"))
    for change in ["duplicate", "sibling", "skipped", "approval", "condition"]:
        plan = definition()
        if change == "duplicate":
            plan["graph"]["stages"][-1]["branches"][1] = "summary"
        if change == "sibling":
            plan["steps"][-1]["inputTemplate"]["text"]["$from"] = "steps.summary.text"
        if change == "skipped":
            plan["steps"][2]["inputTemplate"]["text"]["$from"] = "steps.ocr.text"
        if change == "approval":
            plan["steps"][2]["approval"] = w02.definition["steps"][1]["approval"]
        if change == "condition":
            plan["graph"]["stages"][0]["field"] = "missing"
        call("/admin/workflows", plan, status=400)
    version = publish(definition())
    path = submit(version, "scan")
    call(path, role="peer", status=404)
    call(path + "/audit", role="peer", status=404)
    call(path, role="peer", method="DELETE", status=404)
    call(path, role="reviewer", status=403)
    call(path, role="foreign", status=403)
    call(path, role="tenant", status=404)
    run = success(path, "ocr")
    limit = sum(n["reservation"] for n in run["nodeStates"].values()) - 1
    assert limit > 0
    path = submit(publish(definition(limit)), "scan")
    denied = wait(path, "FAILED")
    assert denied["errorCode"] == "BUDGET_EXCEEDED" and denied["nodeStates"]["join"]["status"] == "FAILED"
    assert call(path + "/audit")[-1]["detail"]["reserved"] == sum(n["reservation"] for n in denied["nodeStates"].values())
    assert len(call(path + "/children")) == 2
    assert sql(f"select count(*) from ai_runs where idempotency_key like 'workflow-{uuid.UUID(path.split('/')[-1])}-%'") == "2"
    print("PASS invalid graphs, isolation, atomic budget rollback", limit, flush=True)
    sql("""create function delay_pair() returns trigger language plpgsql as $$
        begin
          if exists(select 1 from ai_runs where run_id=new.run_id and idempotency_key ~ '-[45]$') then
            new.available_at := clock_timestamp() + interval '90 seconds';
          end if;
          return new;
        end $$;
        create trigger hold_pair before insert on ai_work_items for each row execute function delay_pair();""")
    invalid = definition()
    invalid["steps"][-1]["inputTemplate"]["fields"][0]["enum"] = ["Other"]
    path, _ = pending(publish(invalid))
    invalid_child = uuid.UUID(call(path + "/children")[-1]["runId"])
    sql(f"update ai_work_items set available_at=clock_timestamp() where run_id='{invalid_child}'")
    failed = wait(path, "FAILED")
    assert failed["errorCode"] == "OUTPUT_INVALID" and failed["nodeStates"]["summary"]["status"] == "CANCELLED"
    print("PASS invalid branch output, sibling cancelled", flush=True)
    for event in ["failure", "child", "parent", "expiry"]:
        path, child = pending(version)
        if event == "failure":
            sql(f"update ai_runs set deadline_at=clock_timestamp() where run_id='{uuid.UUID(child)}'")
        if event == "child":
            call("/runs/" + child, role="owner", method="DELETE")
        if event == "parent":
            call(path, method="DELETE")
        if event == "expiry":
            sql(f"update platform_workflow_runs set deadline_at=clock_timestamp() where workflow_run_id='{uuid.UUID(path.split('/')[-1])}'")
        result = wait(path, {"failure": "FAILED", "expiry": "TIMED_OUT"}.get(event, "CANCELLED"))
        children = call(path + "/children")
        assert children[-1]["status"] == "CANCELLED" and not result.get("output")
        assert len([a for a in call(path + "/audit") if a["action"] in
                    ["WORKFLOW_RUN_FAILED", "WORKFLOW_RUN_TIMED_OUT", "WORKFLOW_RUN_CANCELLED"]]) == 1
        print("PASS", event, result["status"], [c["status"] for c in children], flush=True)
    path, child = pending(version)
    sql(f"update ai_work_items set available_at=clock_timestamp() where run_id='{uuid.UUID(child)}'")
    for _ in range(80):
        run = call(path)
        if run["nodeStates"]["summary"]["status"] == "SUCCEEDED":
            assert run["status"] == "RUNNING" and not run.get("output")
            return path, call(path + "/children")
        time.sleep(.1)
    raise AssertionError(run)


def port():
    with socket.socket() as sock:
        sock.bind((fixture.HOST, 0))
        return sock.getsockname()[1]


def main(upgrade):
    fixture.API_PORT, fixture.DB_PORT = port(), port()
    with tempfile.TemporaryDirectory(prefix="w03-", dir="/tmp") as temp:
        w02.state = state = Path(temp)
        with fixture.database(state) as (env, seed_tenant), fixture.issuer() as (issuer, sign):
            if upgrade:
                with fixture.app(state, dict(env, SPRING_FLYWAY_TARGET="22"), "jwt", issuer):
                    w02.verify_migrations(22)
                    sql("""insert into platform_workflows(tenant_id,application_id,workflow_key,version,name,
                        input_schema,output_schema,created_by)
                        select tenant_id,'product-a','legacy',1,'Legacy',input_schema,output_schema,'w02-author'
                        from capability_releases where capability_id='text-generation' and version=1;
                        insert into platform_workflow_steps(workflow_id,tenant_id,application_id,ordinal,
                            step_key,capability_id,capability_version,binding_revision,input_template)
                        select workflow_id,tenant_id,application_id,1,'legacy','text-generation',1,1,
                            '{"text":{"$from":"input.text"}}' from platform_workflows where workflow_key='legacy';""")
                w02.upgrade_stages(env, issuer, 22)
            env.update(PLATFORM_RUNTIME_WORKER_ENABLED="true", PLATFORM_WORKER_POLL_INTERVAL="PT0.2S",
                       PLATFORM_WORKFLOW_POLL_INTERVAL_MILLISECONDS="150", PLATFORM_WORKFLOW_RETRY_DELAY_MILLISECONDS="150")
            with fixture.app(state, env, "jwt", issuer):
                w02.verify_migrations(24)
                if upgrade:
                    w02.tokens.update(w02.issue(sign))
                    legacy = call("/workflows/legacy/versions/1/runs", {"input": {"text": "Legacy"}}, status=202, key="legacy")
                    wait("/workflows/runs/" + legacy["workflowRunId"], "SUCCEEDED")
                    print("PASS V22 legacy run after V24", flush=True)
                seed_tenant()
                path, children = check(sign)
                assert " ERROR " not in (state / "api-jwt.log").read_text()
            sql("update ai_work_items set available_at=clock_timestamp() where status='READY'")
            with fixture.app(state, env, "jwt", issuer):
                success(path, "parse")
                assert [c["runId"] for c in children] == [c["runId"] for c in call(path + "/children")]
                assert "ERROR:" not in (state / "postgres.log").read_text()
                assert " ERROR " not in (state / "api-jwt.log").read_text()
                print("PASS JVM restart, same child IDs, no duplicate ledger")


if __name__ == "__main__":
    assert __debug__
    parser = argparse.ArgumentParser()
    parser.add_argument("--upgrade", action="store_true")
    main(parser.parse_args().upgrade)
