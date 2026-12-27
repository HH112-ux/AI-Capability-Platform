#!/usr/bin/env python3
"""P03 HTTP regression in the P02 disposable loopback fixture. No worker or model requests."""

from concurrent.futures import ThreadPoolExecutor
from importlib import import_module
import json
import os
from pathlib import Path
import secrets
import socket
import subprocess
import tempfile

fixture = import_module("check-p02")
fixture.API_PORT, fixture.DB_PORT = 18093, 15493
TENANT = fixture.TENANT
CATALOG = "platform.catalog.manage"
ADMIN = "/api/v1/apps/product-a/admin"
TARGET = ADMIN + "/apps/product-a"
DEPLOYMENTS = TARGET + "/deployments"
CAP = TARGET + "/capabilities/text-generation"
BINDINGS = CAP + "/bindings"
V1 = CAP + "/versions/1"
KEY = secrets.token_hex(20)
PROMPT = "p03-private-prompt-" + secrets.token_hex(8)
STUB = "local-deterministic"


def routing():
    a, b = TENANT + "/product-a", TENANT + "/product-b"

    def cloud(*grants):
        return {"provider": "openai", "url": "https://p03.invalid/private-endpoint",
                "model": "synthetic-cloud", "api-key": KEY, "grants": list(grants)}

    return {"SPRING_APPLICATION_JSON": json.dumps({"platform": {"routing": {
        "local-only": [b], "deployments": {
            "alpha": cloud(a, b), "disabled": dict(cloud(a), disabled=True),
            "beta": {"provider": "ollama", "url": "http://127.0.0.1:1",
                     "model": "synthetic-local", "grants": [b]},
            "other": cloud(fixture.OTHER + "/product-a"),
        }}}}), "PLATFORM_BILLING_MODEL_RATES": "@alpha=10/20"}


def call(*args, **kwargs):
    result = fixture.call(*args, **kwargs)
    body = json.dumps(result)
    assert all(value not in body for value in (KEY, PROMPT, "p03.invalid", "127.0.0.1:1",
                                               "apiKey", "api-key", "grants", "systemPrompt"))
    return result


def fixture_sql(state, sql):
    subprocess.run(["psql", "-X", "-h", str(state), "-p", str(fixture.DB_PORT),
                    "-U", "ai_platform_owner", "-d", "ai_platform", "-v", "ON_ERROR_STOP=1"],
                   check=True, env={"PATH": os.environ["PATH"]}, text=True, input=sql)


def check_first_activation(token, admin, stub, update):
    manager = token(fixture.MANAGE)
    path = fixture.A + "/p03-new"
    target = ADMIN + "/apps/p03-new"
    bindings = target + "/capabilities/text-generation/bindings"
    activate = target + "/capabilities/text-generation/versions/1/activate"
    first = dict(update, textModel=STUB, expectedRevision=0)
    call(200, path, manager, "PUT", {"displayName": "P03 synthetic application"})
    call(403, bindings, admin, code="APPLICATION_INACTIVE")
    call(403, activate, admin, "POST", first, "APPLICATION_INACTIVE")
    call(200, path + "/status", manager, "PUT", {"active": True})
    assert call(200, target + "/deployments", admin) == [stub]
    empty = call(200, bindings, admin)
    assert empty == {"historyComplete": False, "history": []}
    call(403, activate, admin, "POST", dict(first, textModel="@alpha"))
    receipt = call(200, activate, admin, "POST", first)
    saved = call(200, bindings, admin)
    assert saved["historyComplete"] and saved["current"]["contractHash"] == receipt["contractHash"]
    assert saved["current"]["revision"] == 1 and not saved["history"]
    call(409, activate, admin, "POST", first, "BINDING_REVISION_CONFLICT")


def check(token, state):
    admin = token(CATALOG)
    other = token(CATALOG, tenant=fixture.OTHER)
    for path in [DEPLOYMENTS, BINDINGS]:
        call(401, path)
        for scope in [fixture.MANAGE, fixture.READ, "capabilities.read", "platform.access.manage"]:
            call(403, path, token(scope))
        call(403, path, token(CATALOG, "product-b"))
        call(404, path.replace("/admin/apps/product-a", "/admin/apps/other-only"), admin,
             code="APPLICATION_NOT_FOUND")

    stub = {"reference": STUB, "provider": "stub", "model": STUB, "local": True, "ratesConfigured": False}
    assert call(200, DEPLOYMENTS, admin) == [
        {"reference": "@alpha", "provider": "openai", "model": "synthetic-cloud",
         "local": False, "ratesConfigured": True}, stub]
    assert call(200, ADMIN + "/apps/product-b/deployments", admin) == [
        {"reference": "@beta", "provider": "ollama", "model": "synthetic-local",
         "local": True, "ratesConfigured": False}, stub]
    assert [d["reference"] for d in call(200, DEPLOYMENTS, other)] == ["@other", STUB]
    empty = call(200, BINDINGS, other)
    assert not empty.get("current") and not empty["historyComplete"] and empty["history"] == []
    initial = call(200, BINDINGS, admin)
    assert initial["historyComplete"] and initial["history"] == []
    assert initial["current"]["revision"] == 1 and initial["current"]["bindingRevision"] == "1"
    update = {"textModel": "@alpha", "extractionModel": STUB, "systemPrompt": PROMPT,
              "maximumOutputTokens": 256, "budgetLimit": 50000000,
              "dailyBudgetLimit": 100000000, "timeoutSeconds": 60}
    check_first_activation(token, admin, stub, update)
    activate = dict(update, expectedRevision=1)
    call(403, V1 + "/activate", token(fixture.MANAGE), "POST", activate)
    for denied in ["@beta", "@alpha|@beta", "@other", "unlisted"]:
        call(403, V1 + "/activate", admin, "POST", dict(activate, textModel=denied))
    call(503, V1 + "/activate", admin, "POST", dict(activate, textModel="@disabled"), "MODEL_DISABLED")
    call(409, V1 + "/activate", admin, "POST", dict(activate, expectedRevision=0), "BINDING_REVISION_CONFLICT")
    assert call(200, BINDINGS, admin) == initial
    candidate = call(200, V1 + "/candidates", admin, "POST", update)
    pending = call(200, BINDINGS, admin)
    assert pending["historyComplete"] and pending["current"] == initial["current"]
    assert pending["history"][0]["status"] == "CANDIDATE"
    call(409, V1 + "/rollback", admin, "POST", {"targetBindingRevision": candidate["bindingRevision"],
         "expectedCurrentRevision": 1}, "BINDING_NOT_HISTORICAL")

    release = next(r for r in call(200, ADMIN + "/capabilities", admin)
                   if r["capabilityId"] == "text-generation")
    request = {k: release[k] for k in ("kind", "inputSchema", "outputSchema")}
    request["executionPlan"] = {"executor": "prompt-completion", "executorVersion": 1}
    assert call(201, ADMIN + "/capabilities/releases", admin, "POST", request)["version"] == 2
    v2 = CAP + "/versions/2/activate"
    with ThreadPoolExecutor(max_workers=2) as pool:
        results = list(pool.map(lambda _: call((200, 409), v2, admin, "POST", activate), range(2)))
    assert sorted(r.get("code", "OK") for r in results) == ["BINDING_REVISION_CONFLICT", "OK"]
    active = call(200, BINDINGS, admin)
    assert active["historyComplete"] and len(active["history"]) == 2
    current = active["current"]
    assert (current["version"], current["bindingRevision"], current["revision"]) == (2, "1", 2)
    assert current["textModel"] == "@alpha" and "updatedBy" not in current
    rollback = {"targetBindingRevision": 1, "expectedCurrentRevision": 1}
    call(409, V1 + "/activate", admin, "POST", activate, "BINDING_REVISION_CONFLICT")
    call(409, V1 + "/rollback", admin, "POST", rollback, "BINDING_REVISION_CONFLICT")
    assert call(200, BINDINGS, admin) == active
    call(200, V1 + "/rollback", admin, "POST", dict(rollback, expectedCurrentRevision=2))
    restored = call(200, BINDINGS, admin)
    assert restored["historyComplete"] and restored["current"]["revision"] == 3
    assert restored["current"]["contractHash"] == initial["current"]["contractHash"]
    assert call(200, BINDINGS, other) == empty

    # Simulate an incomplete legacy archive and a deployment that is no longer granted.
    fixture_sql(state, f"""
        delete from application_capability_bindings where tenant_id = '{TENANT}' and application_id = 'product-a'
            and capability_id = 'text-generation' and version = 1 and binding_revision = 1;
        update application_capability_bindings set text_model = '@beta' where tenant_id = '{TENANT}'
            and application_id = 'product-a' and capability_id = 'text-generation' and version = 2;
    """)
    partial = call(200, BINDINGS, admin)
    assert not partial["historyComplete"] and len(partial["history"]) == 2
    assert partial["current"] == restored["current"] and "@beta" not in json.dumps(partial)
    call(403, CAP + "/versions/2/rollback", admin, "POST", dict(rollback, expectedCurrentRevision=3))
    assert call(200, BINDINGS, admin) == partial
    fixture_sql(state, f"""
        delete from application_capability_bindings where tenant_id = '{TENANT}' and application_id = 'product-a'
            and capability_id = 'text-generation' and status = 'ACTIVE';
    """)
    missing = call(200, BINDINGS, admin)
    assert missing == {"historyComplete": False, "history": partial["history"]}
    call(409, V1 + "/activate", admin, "POST", dict(activate, expectedRevision=0), "BINDING_REVISION_CONFLICT")
    call(200, fixture.A + "/product-b/status", token(fixture.MANAGE), "PUT", {"active": False})
    call(403, ADMIN + "/apps/product-b/deployments", admin, code="APPLICATION_INACTIVE")
    call(200, ADMIN + "/access/subjects/synthetic-operator",
         token("platform.access.manage", subject="revoker"), "PUT",
         {"blocked": True, "reason": "P03 fixture"})
    for path in [DEPLOYMENTS, BINDINGS]:
        call(403, path, admin, code="SUBJECT_ACCESS_REVOKED")


def main():
    for port in (fixture.API_PORT, fixture.DB_PORT):
        with socket.socket() as sock:
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            sock.bind((fixture.HOST, port))
    with tempfile.TemporaryDirectory(prefix="platform-p03-", dir="/tmp") as directory:
        state = Path(directory)
        with fixture.database(state) as (env, seed), fixture.issuer() as (url, token):
            with fixture.app(state, env | routing(), "jwt", url):
                seed()
                check(token, state)
            log = (state / "api-jwt.log").read_text()
            assert KEY not in log and PROMPT not in log
    print("P03 passed: grants, isolation, redaction, candidate, concurrent activation, stale writes, rollback, gaps.")


if __name__ == "__main__":
    main()
