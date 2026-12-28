"""Offline Agent acceptance. PostgreSQL and signing keys live only for this process."""
import argparse
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
import signal
import socket
import sys
import tempfile
import time
import uuid

import w02
from w02 import fixture, call, sql, tokens, wait

root = "/agents/runs"
scope = "agents.run tools.execute tools.read tools.propose"
task = dict(goal="大写并核对", text="order-a123", maxSteps=4, timeoutSeconds=20,
            maxTokens=500, maxSimulatedMicrounits=1000, approvalSeconds=10)


def port():
    with socket.socket() as sock:
        sock.bind((fixture.HOST, 0))
        return sock.getsockname()[1]


def seed():
    for key, effect, stub in [("agent-normalize", "READ_ONLY", "uppercase"),
                              ("agent-check", "READ_ONLY", "echo"), ("agent-review", "PROPOSAL", "echo")]:
        call("/admin/tools", dict(toolKey=key, name=key, effect=effect, endpoint="stub://" + stub,
                                  inputSchema=w02.definition["inputSchema"], outputSchema=w02.definition["outputSchema"]),
             "admin", 201)
    sql("""
        insert into platform_agent_grants (tenant_id,application_id,tool_id,submitter,reviewer,target)
        select tenant_id,application_id,tool_id,'w02-author',
               case when effect='PROPOSAL' then 'w02-reviewer' end,
               case when effect='PROPOSAL' then 'local-draft' end
        from platform_tools where application_id='product-a' and tool_key like 'agent-%'
    """)
    assert sql("select count(*) from platform_agent_grants") == "3"


def start(role="author", **options):
    body = dict(task, **options)
    key = str(uuid.uuid4())
    run = call(root, body, role, 202, key)
    assert run["agentRunId"] == call(root, body, role, 202, key)["agentRunId"]
    return root + "/" + run["agentRunId"]


def stopped(path, reason, steps, role="author"):
    deadline = time.monotonic() + 8
    while (run := call(path, role=role))["status"] != "STOPPED":
        assert time.monotonic() < deadline, run
        time.sleep(.08)
    assert run["state"]["reason"] == reason and run["state"]["steps"] == steps, run
    assert run["audit"][-1]["detail"]["reason"] == reason and "output" not in run["state"]
    print("PASS", reason, steps, flush=True)


def pending(**options):
    path = start(goal="核对并审批", **options)
    run = wait(path, "WAITING_APPROVAL")
    proposal = "/tools/proposals/" + run["state"]["proposalId"]
    record = call(proposal, role="reviewer")
    assert record["agentRunId"] == run["agentRunId"] and record["input"]["text"] == task["text"]
    assert record["target"] == "local-draft" and record["status"] == "PENDING"
    return path, proposal, dict(decision="APPROVED", requestHash=record["requestHash"])


def decisions():
    path, proposal, body = pending()
    assert call("/tools/proposals", role="outsider") == []
    assert len(call("/tools/proposals", role="reviewer")) == 1
    call(proposal, role="outsider", status=403)
    decide = proposal + "/decisions"
    call(decide, body, "outsider", 403)
    call(decide, dict(body, requestHash="0"*64), "reviewer", 409)
    with ThreadPoolExecutor(8) as pool:
        receipts = list(pool.map(lambda _: call(decide, body, "reviewer"), range(16)))
    assert all(r == receipts[0] for r in receipts)
    run = wait(path, "SUCCEEDED")
    assert run["state"]["output"] == task["text"] and run["state"]["steps"] == 2
    assert [a["action"] for a in run["audit"]] == [
        "AGENT_SUBMITTED", "AGENT_RUNNING", "AGENT_WAITING_APPROVAL", "AGENT_SUCCEEDED"]
    assert run["audit"][-1]["detail"]["decision"] == "APPROVED"
    assert sql(f"""select count(*) from platform_audit_events where resource_id='{run["state"]["proposalId"]}'
                   and action='TOOL_PROPOSAL_APPROVED'""") == "1"
    call(decide, dict(body, decision="REJECTED"), "reviewer", 409)
    print("PASS named approval x16, one resume", run["agentRunId"], flush=True)
    path, proposal, body = pending()
    body["decision"] = "REJECTED"
    for _ in range(2):
        call(proposal + "/decisions", body, "reviewer")
    stopped(path, "PROPOSAL_REJECTED", 2)
    path, proposal, body = pending(approvalSeconds=1)
    stopped(path, "PROPOSAL_EXPIRED", 2)
    call(proposal + "/decisions", body, "reviewer", 409)
    path, proposal, body = pending()
    assert call(path, method="DELETE")["status"] == "CANCELLED"
    call(proposal + "/decisions", body, "reviewer", 409)
    assert call(path)["state"]["reason"] == "MANUAL_CANCEL"
    print("PASS manual cancel", flush=True)
    path, proposal, body = pending()
    # Only in this disposable database. The grant changes in the same commit as approval,
    # so no scheduler timing assumption can allow resumption first.
    sql("""
        create function block_agent_restore() returns trigger language plpgsql security definer
        set search_path=pg_catalog,public as $$
        begin
            update public.platform_agent_grants set enabled=false where tool_id=new.tool_id;
            return new;
        end $$;
        create trigger revoke_on_approval after update on platform_tool_proposals
            for each row when (new.agent_run_id is not null and new.decision='APPROVED')
            execute function block_agent_restore();
    """)
    assert call(proposal + "/decisions", body, "reviewer")["status"] == "APPROVED"
    stopped(path, "ACCESS_REVOKED", 2)
    sql("""
        drop trigger revoke_on_approval on platform_tool_proposals;
        drop function block_agent_restore();
        update platform_agent_grants set enabled=true;
    """)
    assert call(path)["status"] == "STOPPED"
    print("PASS approval followed by revocation before resume", flush=True)


def check():
    path = start()
    run = wait(path, "SUCCEEDED", "STOPPED")
    assert run["status"] == "SUCCEEDED" and run["state"]["output"] == "ORDER-A123", run
    assert run["state"]["costStatus"] == "UNKNOWN" and run["state"]["steps"] == 2
    details = [x["detail"] for x in run["audit"][1:-1]]
    assert [d["tool"] for d in details] == ["agent-normalize", "agent-check"]
    for d in details:
        assert d["intent"] and d["rationale"] and d["elapsedMicros"] > 0
        assert d["tokens"] > 0 and d["costStatus"] == "UNKNOWN" and d["inputSummary"] and d["outputSummary"]
        assert call("/tools/invocations/" + d["invocationId"])["output"]["text"] == "ORDER-A123"
    assert sum(d["tokens"] for d in details) * 2 == run["state"]["simulatedMicrounits"]
    print("PASS multistep trace", run["agentRunId"], flush=True)
    assert details[0]["outputSummary"] == details[1]["inputSummary"] != details[0]["inputSummary"]
    assert wait(start(text="UPPER"), "SUCCEEDED")["state"]["steps"] == 1
    call(root, dict(task, maxSteps=0), status=400, key="zero")
    call(root, dict(task, maxTokens=50001), status=400, key="unbounded")
    call(root, task, status=202, key="same-key")
    call(root, dict(task, goal="审批"), status=409, key="same-key")
    call(path, role="peer", status=404)
    call(path, role="other", status=403)
    call(path, role="peer", method="DELETE", status=404)
    call(root, task, "reviewer", 403, "forbidden")
    call("/tools/agent-check/versions/1/invocations", {"input": {"text": "x"}}, status=403, key="direct")
    stopped(start(role="peer"), "TOOL_DENIED", 0, "peer")
    stopped(start(role="reader", goal="审批"), "TOOL_DENIED", 0)
    stopped(start(goal="直接写入"), "TOOL_DENIED", 0)
    stopped(start(maxSteps=1), "STEP_LIMIT", 1)
    stopped(start(maxTokens=30), "TOKEN_LIMIT", 1)
    stopped(start(maxSimulatedMicrounits=60), "COST_LIMIT", 1)
    for _ in range(3):
        stopped(start(goal="审批", timeoutSeconds=1), "TIME_LIMIT", 1)
    decisions()
    path, proposal, body = pending()
    call("/admin/access/subjects/w02-reviewer", dict(blocked=True, reason="test"),
         "admin", method="PUT")
    call(proposal + "/decisions", body, "reviewer", 403)
    stopped(path, "ACCESS_REVOKED", 2)
    stopped(start(goal="审批"), "ACCESS_REVOKED", 0)
    sql("update platform_agent_grants set reviewer='w02-outsider' where reviewer='w02-reviewer'")
    for disable in (False, True):
        path = start()
        deadline = time.monotonic() + 5
        while call(path)["state"]["steps"] == 0:
            assert time.monotonic() < deadline
            time.sleep(.02)
        if disable:
            call("/admin/tools/agent-check/versions/1", role="admin", method="DELETE", status=204)
        else:
            sql("update platform_agent_grants set enabled=false where tool_id in "
                "(select tool_id from platform_tools where tool_key='agent-check')")
        stopped(path, "TOOL_DENIED", 1)
        sql("update platform_agent_grants set enabled=true")
    assert sql("select count(*) from platform_tool_invocations where status <> 'SUCCEEDED'") == "0"
    path = start(goal="审批")
    run = wait(path, "WAITING_APPROVAL")
    call("/admin/access/subjects/w02-author", dict(blocked=True, reason="test"), "admin", method="PUT")
    call(path, status=403)
    deadline = time.monotonic() + 5
    while sql(f"""select state->>'reason' from platform_agent_runs
                 where agent_run_id='{run["agentRunId"]}' and status='STOPPED'""") != "ACCESS_REVOKED":
        assert time.monotonic() < deadline
        time.sleep(.08)
    print("PASS blocked subject cannot read or resume", flush=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--upgrade", action="store_true")
    args = parser.parse_args()
    assert __debug__
    fixture.API_PORT, fixture.DB_PORT = port(), port()
    with tempfile.TemporaryDirectory(prefix="w04-", dir="/tmp") as tmp:
        state = w02.state = Path(tmp)
        with fixture.database(state) as (env, _), fixture.issuer() as (issuer, sign):
            tokens.update(w02.issue(sign))
            tokens.update(admin=sign("tools.manage tools.read platform.access.manage", subject="w02-admin"),
                          author=sign(scope, subject="w02-author"), peer=sign(scope, subject="w02-peer"),
                          reader=sign("agents.run tools.execute tools.read", subject="w02-author"),
                          other=sign(scope, app="product-b", subject="w02-author"))
            try:
                if args.upgrade:
                    with fixture.app(state, dict(env, SPRING_FLYWAY_TARGET="22"), "jwt", issuer):
                        w02.verify_migrations(22)
                        w02.seed()
                        print("V22 ready with W02 tools and grants", flush=True)
                    w02.upgrade_stages(env, issuer, 22)
                env.update(PLATFORM_RUNTIME_WORKER_ENABLED="true", PLATFORM_AGENT_POLLMS="250")
                with fixture.app(state, env, "jwt", issuer):
                    w02.verify_migrations(24)
                    assert sql("select count(*) from platform_agent_grants") == "0"
                    if args.upgrade:
                        assert sql("select count(*) from platform_workflow_tool_grants where enabled") == "2"
                    seed()
                    check()
                    assert "ERROR:" not in (state / "postgres.log").read_text()
                    assert " ERROR " not in (state / "api-jwt.log").read_text()
            finally:
                log = (state / "api-jwt.log").read_text()
                assert not any(x in log for x in [*tokens.values(), env["SPRING_DATASOURCE_PASSWORD"],
                                                   env["SPRING_FLYWAY_PASSWORD"], "Bearer "])
                (fixture.ROOT / "target/w04/check-api.log").write_text(log)
    print("PASS cleanup and log checks", flush=True)


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(0))
    main()
