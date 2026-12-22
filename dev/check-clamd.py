#!/usr/bin/env python3
"""Verify upload scanning with a real clamd, official signatures and EICAR.

The script uses disposable Compose resources, random database passwords and a
temporary override. It never reads .env or real credentials.
"""

import argparse
from datetime import datetime, timezone
import json
import os
import re
import secrets
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
APP = "/api/v1/apps/product-a"
SPACE = "clamd-drill"


class CheckFailure(RuntimeError):
    pass


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--image",
        default="ai-capability-platform-api:latest",
        help="Candidate API image containing this checkout",
    )
    parser.add_argument(
        "--clamd-image",
        help="Already-built hardened clamd image; otherwise build one from ops/security/clamd",
    )
    parser.add_argument(
        "--clamav-base",
        help="Approved ClamAV base image digest used when --clamd-image is omitted",
    )
    parser.add_argument(
        "--expect-expired", action="store_true",
        help="Negative drill only: require a genuinely expired database, 503 and no writes",
    )
    args = parser.parse_args()
    if args.clamd_image is None and not args.clamav_base:
        parser.error("--clamav-base is required when --clamd-image is omitted")

    suffix = secrets.token_hex(6)
    project = f"clamd-drill-{suffix}"
    passwords = {
        "POSTGRES_PASSWORD": secrets.token_hex(24),
        "PLATFORM_DATABASE_RUNTIME_PASSWORD": secrets.token_hex(24),
        "PLATFORM_DATABASE_MIGRATOR_PASSWORD": secrets.token_hex(24),
    }
    env = {
        key: value
        for key, value in os.environ.items()
        if not key.startswith(("PLATFORM_", "COMPOSE_", "SPRING_", "POSTGRES_", "CLAMAV_"))
    }
    env.update(passwords)
    built_clamd_image = args.clamd_image is None
    clamd_image = args.clamd_image or f"clamd-drill-{suffix}:local"
    env["CLAMD_CHECK_IMAGE"] = args.image
    env["CLAMD_CHECK_CLAMD_IMAGE"] = clamd_image
    env["CLAMAV_PLATFORM"] = "linux/amd64"

    def redact(value: str) -> str:
        for secret in passwords.values():
            value = value.replace(secret, "[redacted]")
        return value

    def run(
        argv: list[str],
        *,
        input_bytes: bytes | None = None,
        check: bool = True,
        label: str | None = None,
    ) -> subprocess.CompletedProcess:
        completed = subprocess.run(
            argv,
            cwd=ROOT,
            env=env,
            input=input_bytes,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            check=False,
        )
        if check and completed.returncode != 0:
            detail = (completed.stderr + completed.stdout).decode("utf-8", errors="replace").strip()[-2500:]
            raise CheckFailure(f"{label or ' '.join(argv[:3])} exited {completed.returncode}: {redact(detail)}")
        return completed

    with tempfile.TemporaryDirectory(prefix="pcd-") as folder:
        override = Path(folder) / "compose-clamd-check.yaml"
        override.write_text("""
services:
  api:
    image: ${CLAMD_CHECK_IMAGE}
    ports: !override ["127.0.0.1::8080"]
    environment:
      PLATFORM_KNOWLEDGE_SCAN_MODE: clamd
      PLATFORM_KNOWLEDGE_SCAN_SOCKET: /run/clamav/clamd.ctl
      PLATFORM_KNOWLEDGE_SCAN_TIMEOUT: 10s
      PLATFORM_KNOWLEDGE_SCAN_CONCURRENCY: "2"
      PLATFORM_KNOWLEDGE_EMBEDDING_MODE: disabled
    depends_on:
      postgres:
        condition: service_healthy
      clamd:
        condition: service_healthy
  postgres:
    ports: !reset []
    volumes: !reset []
  clamd:
    image: ${CLAMD_CHECK_CLAMD_IMAGE}
""", encoding="utf-8")
        compose_command = [
            "docker",
            "compose",
            "--env-file",
            os.devnull,
            "-p",
            project,
            "-f",
            str(ROOT / "compose.yaml"),
            "-f",
            str(ROOT / "compose.clamd-container.yaml"),
            "-f",
            str(override),
        ]

        def compose(
            *compose_args: str,
            input_bytes: bytes | None = None,
            check: bool = True,
        ) -> subprocess.CompletedProcess:
            return run(
                compose_command + list(compose_args),
                input_bytes=input_bytes,
                check=check,
                label="docker compose " + compose_args[0],
            )

        def cleanup() -> None:
            compose("down", "--volumes", "--remove-orphans", "--timeout", "8")
            if built_clamd_image:
                run(["docker", "image", "rm", "-f", clamd_image], check=False)

        def request(
            base: str,
            path: str,
            expected: int | None,
            body: bytes | None = None,
            content_type: str | None = None,
            method: str | None = None,
        ) -> tuple[int, object | None, bytes]:
            headers = {}
            if content_type:
                headers["Content-Type"] = content_type
            req = urllib.request.Request(base + path, data=body, headers=headers, method=method)
            try:
                response = urllib.request.urlopen(req, timeout=45)
            except urllib.error.HTTPError as error:
                response = error
            except (urllib.error.URLError, TimeoutError) as error:
                raise CheckFailure(f"HTTP request failed for {path}: {error}") from error
            with response:
                raw = response.read()
                state = response.status
                parsed = None
                if raw:
                    try:
                        parsed = json.loads(raw)
                    except (json.JSONDecodeError, UnicodeDecodeError):
                        parsed = None
            if expected is not None and state != expected:
                code = parsed.get("code") if isinstance(parsed, dict) else None
                raise CheckFailure(
                    f"HTTP {method or 'POST'} {path} returned {state}, expected {expected}"
                    + (f" ({code})" if code else "")
                )
            return state, parsed, raw

        def upload(
            base: str,
            source_key: str,
            filename: str,
            data: bytes,
            expected: int,
        ) -> tuple[int, dict]:
            boundary = "clamd-check-" + secrets.token_hex(12)
            body = (
                f"--{boundary}\r\n"
                f'Content-Disposition: form-data; name="file"; filename="{filename}"\r\n'
                "Content-Type: application/octet-stream\r\n\r\n"
            ).encode() + data + f"\r\n--{boundary}--\r\n".encode()
            state, payload, _ = request(
                base,
                f"{APP}/admin/knowledge/{SPACE}/files?sourceKey={source_key}",
                expected,
                body,
                f"multipart/form-data; boundary={boundary}",
            )
            return state, payload if isinstance(payload, dict) else {}

        def document_keys(base: str) -> set[str]:
            _, payload, _ = request(base, f"{APP}/knowledge/{SPACE}/documents", 200)
            if not isinstance(payload, list):
                raise CheckFailure("Document listing did not return a JSON array")
            return {item["sourceKey"] for item in payload}

        def database_counts() -> str:
            script = (
                'PGPASSWORD="$POSTGRES_PASSWORD" exec psql -X -v ON_ERROR_STOP=1 '
                '-U "$POSTGRES_USER" -d "$POSTGRES_DB" -At -F "|" -c "$1"'
            )
            sql = """
                SELECT (SELECT count(*) FROM knowledge_documents) || '|' ||
                       (SELECT count(*) FROM knowledge_file_objects) || '|' ||
                       (SELECT count(*) FROM knowledge_chunks)
            """.strip()
            return compose("exec", "-T", "postgres", "sh", "-c", script, "psql", sql).stdout.decode().strip()

        def metric_values(text: str, metric: str) -> list[float]:
            pattern = re.compile(rf"^{re.escape(metric)}(?:\{{[^}}]*\}})?\s+([0-9.eE+-]+)$")
            values = []
            for line in text.splitlines():
                match = pattern.match(line)
                if match:
                    values.append(float(match.group(1)))
            return values

        try:
            if built_clamd_image:
                print(f"Building hardened clamd image from {args.clamav_base} ...")
                run(
                    [
                        "docker",
                        "build",
                        "--platform",
                        "linux/amd64",
                        "--pull=false",
                        "--build-arg",
                        f"CLAMAV_BASE={args.clamav_base}",
                        "-t",
                        clamd_image,
                        str(ROOT / "ops" / "security" / "clamd"),
                    ],
                    label="docker build clamd",
                )
            else:
                run(["docker", "image", "inspect", clamd_image], label="docker image inspect clamd")

            print("Starting isolated PostgreSQL, API and real clamd ...")
            compose(
                "up",
                "-d",
                "--no-build",
                "--pull",
                "never",
                "--wait",
                "--wait-timeout",
                "180",
                "postgres",
                "clamd",
            )
            compose(
                "exec",
                "-T",
                "postgres",
                "psql",
                "-v",
                "ON_ERROR_STOP=1",
                "--username",
                "ai_platform_owner",
                "--dbname",
                "ai_platform",
                input_bytes=b"""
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
            compose(
                "up",
                "-d",
                "--no-build",
                "--pull",
                "never",
                "--wait",
                "--wait-timeout",
                "180",
                "api",
            )
            address = compose("port", "api", "8080").stdout.decode().strip()
            if not address.startswith("127.0.0.1:"):
                raise CheckFailure("API must bind to a loopback-only dynamic port")
            base = "http://" + address
            deadline = time.monotonic() + 90
            while time.monotonic() < deadline:
                try:
                    _, payload, _ = request(base, "/actuator/health", 200)
                    if isinstance(payload, dict) and payload.get("status") == "UP":
                        break
                except (CheckFailure, urllib.error.URLError, ConnectionError):
                    pass
                time.sleep(0.5)
            else:
                raise CheckFailure("API did not become healthy")

            clamd_container = compose("ps", "-q", "clamd").stdout.decode().strip()
            if not clamd_container:
                raise CheckFailure("clamd container ID was not found")
            inspected = json.loads(run(["docker", "inspect", clamd_container]).stdout)[0]
            host = inspected["HostConfig"]
            config = inspected["Config"]
            security_options = host.get("SecurityOpt") or []
            if host.get("NetworkMode") != "none":
                raise CheckFailure(f"clamd network mode is {host.get('NetworkMode')!r}")
            if not host.get("ReadonlyRootfs"):
                raise CheckFailure("clamd root filesystem is writable")
            if "ALL" not in (host.get("CapDrop") or []):
                raise CheckFailure("clamd container did not drop ALL capabilities")
            if not any(item.startswith("no-new-privileges") for item in security_options):
                raise CheckFailure("clamd no-new-privileges is not enabled")
            if config.get("User") != "100:10001":
                raise CheckFailure(f"clamd runs as unexpected user {config.get('User')!r}")
            if int(host.get("NanoCpus") or 0) != 2_000_000_000:
                raise CheckFailure(f"clamd CPU limit is {host.get('NanoCpus')!r}")
            if int(host.get("Memory") or 0) != 1536 * 1024 * 1024:
                raise CheckFailure(f"clamd memory limit is {host.get('Memory')!r}")
            if int(host.get("PidsLimit") or 0) != 256:
                raise CheckFailure(f"clamd PID limit is {host.get('PidsLimit')!r}")
            tmpfs = (host.get("Tmpfs") or {}).get("/tmp", "")
            if not all(flag in tmpfs for flag in ("noexec", "nosuid", "nodev", "size=64m")):
                raise CheckFailure(f"clamd /tmp tmpfs is not sufficiently restricted: {tmpfs!r}")

            version = compose("exec", "-T", "clamd", "clamdscan", "--version")
            version_text = (version.stdout + version.stderr).decode("utf-8", errors="replace").strip()
            version_match = re.search(r"ClamAV ([0-9.]+)/([0-9]+)/(.+)", version_text)
            if not version_match:
                raise CheckFailure(f"Could not read ClamAV signature version: {version_text!r}")
            signature_version = version_match.group(2)
            try:
                built_at = datetime.strptime(version_match.group(3), "%a %b %d %H:%M:%S %Y").replace(tzinfo=timezone.utc)
            except ValueError as error:
                raise CheckFailure("Could not parse the UTC daily database time") from error
            age = (datetime.now(timezone.utc) - built_at).total_seconds()
            print(f"Loaded daily database {signature_version}, built {built_at.isoformat()}, age {age:.0f}s.")
            if age < 0 or (age > 72 * 3600) != args.expect_expired:
                raise CheckFailure("Signature age does not match the requested 72-hour freshness drill")
            databases = compose(
                "exec", "-T", "clamd", "find", "/var/lib/clamav", "-type", "f", "-name", "*.c[vl]d"
            ).stdout.decode().strip().splitlines()
            if not any("main" in name for name in databases) or not any("daily" in name for name in databases):
                raise CheckFailure(f"Expected main and daily signature databases, found {databases!r}")

            request(
                base,
                f"{APP}/admin/knowledge/spaces",
                201,
                json.dumps({"spaceKey": SPACE, "description": "Disposable clamd drill"}).encode(),
                "application/json",
                "POST",
            )

            clean = b"The refund window is fourteen days. Clamd clean marker.\n"
            if args.expect_expired:
                _, response = upload(base, "expired", "clean.md", clean, 503)
                if response.get("code") != "FILE_SCAN_UNAVAILABLE" or database_counts() != "0|0|0":
                    raise CheckFailure("Expired scanner must block all file writes")
                _, _, raw_metrics = request(base, "/actuator/prometheus", 200)
                if not re.search(rb'^knowledge_scan_signature_rejected_total\{[^}]*reason="expired"[^}]*\} 1(?:\.0)?$',
                                 raw_metrics, re.MULTILINE):
                    raise CheckFailure("No expiry-specific rejection metric for this upload")
                print("PASS: negative drill only. Expired daily database blocked clean upload with HTTP 503 and no writes.")
                return 0

            print("Uploading clean and EICAR files through the API ...")
            upload(base, "clean-before", "clean.md", clean, 200)
            if database_counts() != "1|1|1":
                raise CheckFailure("Clean upload did not commit one document, object and chunk")

            # Construct EICAR at runtime so the repository never embeds a full AV test signature.
            eicar = (
                b"X5O!P%@AP[4\\PZX54(P^)7CC)7}$"
                + b"EICAR-STANDARD-"
                + b"ANTIVIRUS-TEST-FILE!$H+H*"
            )
            if len(eicar) != 68:
                raise CheckFailure("Runtime EICAR fixture has the wrong length")
            _, rejected = upload(base, "eicar", "eicar.txt", eicar, 422)
            if rejected.get("code") != "FILE_REJECTED":
                raise CheckFailure(f"EICAR returned an unexpected error: {rejected!r}")
            if database_counts() != "1|1|1":
                raise CheckFailure("Rejected EICAR upload wrote document, object or chunk rows")

            print("Stopping clamd to verify fail-closed scanning and recovery ...")
            compose("stop", "-t", "5", "clamd")
            _, unavailable = upload(base, "clean-outage", "clean.md", clean, 503)
            if unavailable.get("code") != "FILE_SCAN_UNAVAILABLE":
                raise CheckFailure(f"clamd outage returned an unexpected error: {unavailable!r}")
            if database_counts() != "1|1|1":
                raise CheckFailure("Upload during clamd outage wrote document, object or chunk rows")
            compose(
                "up",
                "-d",
                "--no-build",
                "--pull",
                "never",
                "--wait",
                "--wait-timeout",
                "180",
                "clamd",
            )
            time.sleep(1.0)
            upload(base, "clean-after", "clean-after.md", clean, 200)
            if database_counts() != "2|2|2":
                raise CheckFailure("Recovered clamd did not permit a clean upload")
            expected_documents = {"clean-before", "clean-after"}
            if document_keys(base) != expected_documents:
                raise CheckFailure("Document listing contains unexpected files after scan decisions")

            _, _, raw_metrics = request(base, "/actuator/prometheus", 200)
            metrics = raw_metrics.decode("utf-8", errors="replace")
            available = metric_values(metrics, "knowledge_scan_available")
            success = [line for line in metrics.splitlines()
                       if line.startswith("knowledge_scan_duration_seconds_count")
                       and 'result="success"' in line]
            rejected_metric = [line for line in metrics.splitlines()
                               if line.startswith("knowledge_scan_duration_seconds_count")
                               and 'result="FILE_REJECTED"' in line]
            unavailable_metric = [line for line in metrics.splitlines()
                                  if line.startswith("knowledge_scan_duration_seconds_count")
                                  and 'result="FILE_SCAN_UNAVAILABLE"' in line]
            if not available or not success or not rejected_metric or not unavailable_metric:
                raise CheckFailure("Expected knowledge.scan metrics were not exported")
            if eicar.decode("ascii") in metrics or clean.decode("ascii").strip() in metrics:
                raise CheckFailure("Metrics exposed uploaded file content")

            _, search_payload, _ = request(
                base,
                f"{APP}/knowledge/{SPACE}/search",
                200,
                json.dumps({"query": "refund window", "topK": 10}).encode(),
                "application/json",
            )
            if not isinstance(search_payload, list) or len(search_payload) < 2:
                raise CheckFailure("Recovered clean documents are not searchable")
            log_result = compose(
                "exec", "-T", "clamd", "tail", "-n", "200", "/var/log/clamav/clamd.log"
            )
            clamd_log = (log_result.stdout + log_result.stderr).decode("utf-8", errors="replace")
            if "Eicar-Test-Signature" not in clamd_log:
                raise CheckFailure("Real clamd log does not record the EICAR detection")
            if eicar.decode("ascii") in clamd_log:
                raise CheckFailure("clamd log exposed raw EICAR content")

            print(
                f"PASS: real clamd {version_match.group(1)} signatures {signature_version} "
                f"({', '.join(name.rsplit('/', 1)[-1] for name in databases)}) rejected EICAR."
            )
            print("PASS: clean upload, fail-closed outage, no partial writes and recovery all passed.")
            print(
                "PASS: clamd is non-root, read-only, cap-drop ALL, no-new-privileges, "
                "network=none, 2 CPU, 1536 MiB, 256 PIDs and noexec/nosuid/nodev tmpfs."
            )
            print(
                "PASS: scan metrics exported success, FILE_REJECTED and FILE_SCAN_UNAVAILABLE "
                f"series; available slots reported {int(available[0])}."
            )
            return 0
        except (CheckFailure, OSError) as error:
            logs = compose("logs", "--no-color", "--tail", "40", check=False)
            detail = (logs.stdout + logs.stderr).decode("utf-8", errors="replace")
            print(f"FAIL: {redact(str(error))}", file=sys.stderr)
            if detail.strip():
                print(f"--- compose logs ---\n{redact(detail)[-3000:]}", file=sys.stderr)
            return 1
        finally:
            cleanup()


if __name__ == "__main__":
    sys.exit(main())
