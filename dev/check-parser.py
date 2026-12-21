"""Exercise an already-built image with disposable Compose resources and synthetic inputs."""
import json
import os
import secrets
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def check(image):
    project = "parser-check-" + secrets.token_hex(6)
    env = {k: v for k, v in os.environ.items()
           if not k.startswith(("PLATFORM_", "COMPOSE_", "SPRING_"))}
    for key in ("POSTGRES_PASSWORD", "PLATFORM_DATABASE_RUNTIME_PASSWORD", "PLATFORM_DATABASE_MIGRATOR_PASSWORD"):
        env[key] = secrets.token_hex(24)
    env["TEST_PARSER_IMAGE"] = image
    with tempfile.TemporaryDirectory() as folder:
        override = Path(folder) / "check.yaml"
        override.write_text("""
services:
  api:
    image: ${TEST_PARSER_IMAGE}
    ports: !override ["127.0.0.1::8080"]
  parser:
    image: ${TEST_PARSER_IMAGE}
  postgres:
    ports: !reset []
    volumes: !reset []
""")

        command = ["docker", "compose", "--env-file", os.devnull, "-p", project,
                   "-f", "compose.yaml", "-f", "compose.parser.yaml", "-f", str(override)]

        def compose(*args):
            return subprocess.check_output(command + list(args), cwd=ROOT, env=env, text=True).strip()

        def compose_input(args, input_bytes):
            subprocess.run(command + list(args), cwd=ROOT, env=env, input=input_bytes, check=True)

        try:
            compose("up", "-d", "--no-build", "--pull", "never", "--wait", "postgres", "parser")
            compose_input(
                [
                    "exec", "-T", "postgres", "psql",
                    "-v", "ON_ERROR_STOP=1",
                    "--username", "ai_platform_owner",
                    "--dbname", "ai_platform",
                ],
                b"""
\\getenv runtime_password PLATFORM_DATABASE_RUNTIME_PASSWORD
\\getenv migrator_password PLATFORM_DATABASE_MIGRATOR_PASSWORD
CREATE ROLE platform_runtime LOGIN PASSWORD :'runtime_password' NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOBYPASSRLS;
CREATE ROLE platform_migrator LOGIN PASSWORD :'migrator_password' NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOBYPASSRLS;
GRANT CONNECT ON DATABASE ai_platform TO platform_runtime, platform_migrator;
GRANT CREATE ON DATABASE ai_platform TO platform_migrator;
GRANT USAGE, CREATE ON SCHEMA public TO platform_migrator;
GRANT USAGE ON SCHEMA public TO platform_runtime;
""",
            )
            compose("up", "-d", "--no-build", "--pull", "never", "--wait", "api")
            address = compose("port", "api", "8080")
            if not address.startswith("127.0.0.1:"):
                raise RuntimeError("Test API must be loopback only")
            base = "http://" + address

            def request(path, expected, body=None, content_type="application/json"):
                req = urllib.request.Request(base + path, data=body, headers={"Content-Type": content_type})
                try:
                    response = urllib.request.urlopen(req, timeout=30)
                except urllib.error.HTTPError as error:
                    response = error
                with response:
                    result = json.load(response)
                    if response.status != expected:
                        raise RuntimeError((path, response.status, result.get("code")))
                    return result

            for _ in range(90):
                try:
                    if request("/actuator/health", 200)["status"] == "UP":
                        break
                except (urllib.error.URLError, ConnectionError):
                    pass
                time.sleep(0.5)
            else:
                raise RuntimeError("API did not become healthy")

            app = "/api/v1/apps/product-a/"
            request(app + "admin/knowledge/spaces", 201, b'{"spaceKey":"smoke"}')

            def upload(name, expected):
                data = (f'--check\r\nContent-Disposition: form-data; name="file"; filename="{name}"'
                        '\r\nContent-Type: application/octet-stream\r\n\r\nrefund policy\r\n--check--\r\n')
                return request(app + "admin/knowledge/smoke/files?sourceKey=policy", expected,
                               data.encode(), "multipart/form-data; boundary=check")

            upload("broken.pdf", 422)
            compose("stop", "-t", "2", "parser")
            failure = upload("terms.md", 503)
            if failure.get("code") != "PARSER_UNAVAILABLE":
                raise RuntimeError("Expected isolated parser failure")
            if request(app + "knowledge/smoke/documents", 200) != []:
                raise RuntimeError("Failed upload was persisted")
            request("/actuator/health", 200)
            compose("up", "--no-build", "--pull", "never", "--wait", "parser")
            upload("terms.md", 200)
            hits = request(app + "knowledge/smoke/search", 200, b'{"query":"refund"}')
            if len(hits) != 1 or hits[0]["text"] != "refund policy":
                raise RuntimeError("Recovered parser failed to index the fixture")
            print("Verified invalid PDF, parser outage, no writes, API health and recovery.")
        finally:
            compose("down", "--volumes", "--timeout", "3")


if __name__ == "__main__":
    check(sys.argv[1] if len(sys.argv) == 2 else "ai-capability-platform-api:latest")
