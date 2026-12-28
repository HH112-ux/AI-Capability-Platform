#!/usr/bin/env python3
"""Exercise P02 using a loopback issuer, an offline stub and a fresh local PostgreSQL cluster."""

import argparse
import base64
from concurrent.futures import ThreadPoolExecutor
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import secrets
import socket
import subprocess
import tempfile
from threading import Thread
import time
from urllib.error import HTTPError, URLError
from urllib.request import Request, ProxyHandler, build_opener

from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.asymmetric import padding, rsa

ROOT = Path(__file__).resolve().parents[1]
HOST = "127.0.0.1"
API_PORT, DB_PORT = 18092, 15492
A = "/api/v1/apps/product-a/admin/applications"
B = "/api/v1/apps/product-b/admin/applications"
RUN = "/api/v1/apps/product-b/capabilities/text-generation/versions/1/runs"
MANAGE = "platform.applications.manage"
READ = "platform.applications.read"
TENANT = "local-development-tenant"
OTHER = "p02-synthetic-other"
REGISTER = {"displayName": "Synthetic Fixture"}
RUN_BODY = {"mode": "ASYNC", "input": {"text": "A synthetic P02 check."}}
HTTP = build_opener(ProxyHandler({}))


def b64(data):
    return base64.urlsafe_b64encode(data).rstrip(b"=")


@contextmanager
def issuer():
    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    public = key.public_key().public_numbers()

    def jwk_int(number):
        return b64(number.to_bytes((number.bit_length() + 7) // 8, "big")).decode()

    class Provider(BaseHTTPRequestHandler):
        def do_GET(self):
            if self.path == "/.well-known/openid-configuration":
                body = {"issuer": url, "jwks_uri": url + "/keys",
                        "id_token_signing_alg_values_supported": ["RS256"]}
            elif self.path == "/keys":
                body = {"keys": [{"kty": "RSA", "kid": "p02", "alg": "RS256",
                                  "n": jwk_int(public.n), "e": jwk_int(public.e)}]}
            else:
                self.send_error(404)
                return
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.end_headers()
            self.wfile.write(json.dumps(body).encode())

        def log_message(self, *_args):
            pass

    with ThreadingHTTPServer((HOST, 0), Provider) as server:
        url = f"http://{HOST}:{server.server_port}"
        thread = Thread(target=server.serve_forever, daemon=True)
        thread.start()

        def token(scopes, app="product-a", tenant=TENANT, subject="synthetic-operator"):
            now = int(time.time())
            claims = {"iss": url, "aud": "p02-fixture", "sub": subject,
                      "iat": now, "exp": now + 300, "app_id": app, "tenant_id": tenant, "scope": scopes}
            header = b64(b'{"alg":"RS256","kid":"p02"}')
            payload = b64(json.dumps(claims).encode())
            encoded = header + b"." + payload
            signature = key.sign(encoded, padding.PKCS1v15(), hashes.SHA256())
            return (encoded + b"." + b64(signature)).decode()

        try:
            yield url, token
        finally:
            server.shutdown()
            thread.join()


def call(status, path, token=None, method="GET", body=None, code=None):
    headers = {"Authorization": f"Bearer {token}"} if token else {}
    data = None
    if body is not None:
        data = json.dumps(body).encode()
        headers["Content-Type"] = "application/json"
    if method == "POST":
        headers["Idempotency-Key"] = secrets.token_hex(16)
    request = Request(f"http://{HOST}:{API_PORT}{path}", data, headers, method=method)
    try:
        response = HTTP.open(request, timeout=5)
    except HTTPError as error:
        response = error
    with response:
        allowed = status if isinstance(status, tuple) else (status,)
        assert response.status in allowed, f"{method} {path}: expected {status}, got {response.status}"
        payload = response.read()
    result = json.loads(payload) if payload else None
    if code:
        assert result["code"] == code, (path, result["code"])
    return result


@contextmanager
def database(state):
    env = {"PATH": os.environ["PATH"], "LC_ALL": "C", "PGHOST": str(state), "PGPORT": str(DB_PORT),
           "POSTGRES_USER": "ai_platform_owner", "POSTGRES_DB": "ai_platform",
           "PLATFORM_DATABASE_RUNTIME_PASSWORD": secrets.token_hex(24),
           "PLATFORM_DATABASE_MIGRATOR_PASSWORD": secrets.token_hex(24)}
    cluster = str(state / "db")
    with (state / "postgres-start.log").open("w") as log:
        def pg(*args, input=None):
            subprocess.run(args, env=env, cwd=state, stdout=log, stderr=log,
                           input=input, text=True, check=True)

        pg("initdb", "-D", cluster, "-U", env["POSTGRES_USER"], "--auth-local=trust",
           "--auth-host=scram-sha-256", "--encoding=UTF8", "--locale=C")
        pg("pg_ctl", "-D", cluster, "-l", str(state / "postgres.log"), "-w", "start",
           "-o", f"-h {HOST} -p {DB_PORT} -k {state}")
        try:
            pg("createdb", "-U", env["POSTGRES_USER"], env["POSTGRES_DB"])
            pg("sh", str(ROOT / "dev/init-database.sh"))

            def seed():
                pg("psql", "-v", "ON_ERROR_STOP=1", "-U", env["POSTGRES_USER"], env["POSTGRES_DB"],
                   input=f"""
                   insert into platform_tenants (tenant_id, display_name) values ('{OTHER}', 'Synthetic Tenant');
                   insert into platform_applications (tenant_id, application_id, display_name)
                       values ('{OTHER}', 'product-a', 'Synthetic Anchor'), ('{OTHER}', 'other-only', 'Synthetic Other');
                   """)

            url = f"jdbc:postgresql://{HOST}:{DB_PORT}/ai_platform"
            yield {"SPRING_DATASOURCE_URL": url, "SPRING_DATASOURCE_USERNAME": "platform_runtime",
                   "SPRING_DATASOURCE_PASSWORD": env["PLATFORM_DATABASE_RUNTIME_PASSWORD"],
                   "SPRING_FLYWAY_URL": url, "SPRING_FLYWAY_USER": "platform_migrator",
                   "SPRING_FLYWAY_PASSWORD": env["PLATFORM_DATABASE_MIGRATOR_PASSWORD"]}, seed
        finally:
            pg("pg_ctl", "-D", cluster, "-m", "fast", "-w", "stop")


@contextmanager
def app(state, db_env, mode, issuer_url="", *, jar=None):
    env = {"PATH": os.environ["PATH"], "SERVER_ADDRESS": HOST, "PORT": str(API_PORT),
           "PLATFORM_ENVIRONMENT": "development", "PLATFORM_SECURITY_MODE": mode,
           "PLATFORM_SECURITY_AUDIENCE": "p02-fixture", "PLATFORM_SECURITY_ISSUER_URI": issuer_url,
           "PLATFORM_MODEL_MODE": "stub", "PLATFORM_KNOWLEDGE_EMBEDDING_MODE": "disabled",
           "PLATFORM_RUNTIME_WORKER_ENABLED": "false", **db_env}
    java_home = os.environ.get("JAVA_HOME")
    java = str(Path(java_home) / "bin/java") if java_home else "java"
    jar = jar or ROOT / "target/ai-capability-platform-0.4.0-beta.4.jar"
    with (state / f"api-{mode}.log").open("w") as log:
        process = subprocess.Popen([java, "-jar", str(jar),
                                    "--spring.config.location=classpath:/application.yml"],
                                   cwd=state, env=env, stdout=log, stderr=log)
        try:
            deadline = time.monotonic() + 30
            while process.poll() is None:
                try:
                    call(200, "/actuator/health")
                    break
                except (URLError, AssertionError):
                    if time.monotonic() >= deadline:
                        raise RuntimeError("API did not become ready")
                    time.sleep(0.2)
            else:
                raise RuntimeError(f"{mode} API exited before readiness")
            yield
        finally:
            if process.poll() is None:
                process.terminate()
                try:
                    process.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait()


def check_jwt(token):
    admin = token(MANAGE)
    reader = token(READ)
    consumer = token("runs.create runs.read", "product-b")
    other = token(MANAGE, tenant=OTHER)
    target = A + "/p02-fixture"
    call(401, A)
    call(403, A, token("platform.catalog.manage"))
    call(403, A, consumer)
    call(403, B, admin)
    assert not call(200, A, reader)["canManage"]
    call(403, target, reader, "PUT", REGISTER)
    call(403, target + "/status", reader, "PUT", {"active": True})
    call(400, target + "/status", admin, "PUT", {})
    call(404, target + "/audit", admin, code="APPLICATION_NOT_FOUND")
    call(400, A + "/INVALID", admin, "PUT", REGISTER)
    call(404, A + "/other-only/audit", admin, code="APPLICATION_NOT_FOUND")
    call(404, A + "/other-only/status", admin, "PUT", {"active": False}, "APPLICATION_NOT_FOUND")
    assert {a["applicationId"] for a in call(200, A, other)["applications"]} == {"product-a", "other-only"}

    with ThreadPoolExecutor(max_workers=2) as pool:
        created, replay = list(pool.map(lambda _: call(200, target, admin, "PUT", REGISTER), range(2)))
    assert created == replay and not created["active"]
    call(409, target, admin, "PUT", {"displayName": "Different Fixture"}, "APPLICATION_ALREADY_REGISTERED")
    with ThreadPoolExecutor(max_workers=2) as pool:
        enabled, replay = list(pool.map(
            lambda _: call(200, target + "/status", admin, "PUT", {"active": True}), range(2)))
    assert enabled == replay and enabled["active"]
    assert call(200, target, admin, "PUT", REGISTER) == enabled
    call(200, target + "/status", admin, "PUT", {"active": False})
    audit = call(200, target + "/audit", reader)
    assert [event["action"] for event in audit] == [
        "APPLICATION_DISABLED", "APPLICATION_ENABLED", "APPLICATION_REGISTERED"]
    assert all(set(event) == {"auditId", "action", "createdAt"} for event in audit)
    assert call(200, target + "/audit?limit=1&beforeAuditId=" + audit[0]["auditId"], reader) == audit[1:2]
    assert {a["applicationId"] for a in call(200, A, admin)["applications"]} == {
        "product-a", "product-b", "p02-fixture"}
    call(404, target + "/audit", other, code="APPLICATION_NOT_FOUND")
    call(409, A + "/product-a/status", admin, "PUT", {"active": False}, "APPLICATION_IS_MANAGEMENT_CONTEXT")

    call(202, RUN, consumer, "POST", RUN_BODY)
    path = A + "/product-b/status"
    disabled = call(200, path, admin, "PUT", {"active": False})
    assert not disabled["active"] and disabled == call(200, path, admin, "PUT", {"active": False})
    call(403, RUN, consumer, "POST", RUN_BODY)
    assert [event["action"] for event in call(200, A + "/product-b/audit", admin)] == ["APPLICATION_DISABLED"]
    call(200, path, admin, "PUT", {"active": True})
    call(202, RUN, consumer, "POST", RUN_BODY)
    access_admin = token("platform.access.manage", subject="synthetic-access-admin")
    call(200, "/api/v1/apps/product-a/admin/access/subjects/synthetic-operator",
         access_admin, "PUT", {"blocked": True, "reason": "Synthetic revocation"})
    call(403, A, admin, code="SUBJECT_ACCESS_REVOKED")
    call(403, path, admin, "PUT", {"active": False}, "SUBJECT_ACCESS_REVOKED")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serve", action="store_true",
                        help="Keep a fresh development-mode fixture running until Ctrl+C.")
    args = parser.parse_args()
    for port in (API_PORT, DB_PORT):
        with socket.socket() as sock:
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            sock.bind((HOST, port))
    with tempfile.TemporaryDirectory(prefix="platform-p02-", dir="/tmp") as directory:
        state = Path(directory)
        try:
            if args.serve:
                with database(state) as (db_env, _), app(state, db_env, "development"):
                    print(f"P02 development fixture ready at http://{HOST}:{API_PORT}", flush=True)
                    try:
                        while True:
                            time.sleep(1)
                    except KeyboardInterrupt:
                        return
            with database(state) as (db_env, seed), issuer() as (url, token):
                with app(state, db_env, "jwt", url):
                    seed()
                    check_jwt(token)
                    snapshot = call(200, "/v3/api-docs")
                    if os.environ.get("PLATFORM_UPDATE_OPENAPI") == "1":
                        Path(os.environ["P02_OPENAPI_OUTPUT"]).write_text(json.dumps(snapshot), encoding="utf-8")
                    else:
                        assert snapshot == json.loads((ROOT / "docs/openapi/platform-v1.json").read_text())
                with app(state, db_env, "development"):
                    call(200, A + "/product-b/status", method="PUT", body={"active": False})
                    call(403, RUN, method="POST", body=RUN_BODY, code="APPLICATION_INACTIVE")
                    call(200, A + "/product-b/status", method="PUT", body={"active": True})
        except Exception:
            for log in state.glob("*.log"):
                lines = log.read_text().splitlines()
                failures = [line for line in lines if "Exception" in line or "ERROR" in line or "FATAL" in line]
                print(f"{log.name} (failure summary):")
                print("\n".join((failures or lines)[-4:]))
            raise
    print("P02 passed: JWT authorization, tenant isolation, concurrency, lifecycle audit, rejected new runs, development guard and OpenAPI.")


if __name__ == "__main__":
    main()
