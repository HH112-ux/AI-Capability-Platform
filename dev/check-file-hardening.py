#!/usr/bin/env python3
"""Verify parser seccomp/AppArmor isolation and resource-exhaustion behavior.

The script uses disposable Compose resources, random database passwords and a
loopback-only API port. It never reads .env or real credentials.
"""

import argparse
import concurrent.futures
import io
import json
import os
import re
import secrets
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.request
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
APP = "/api/v1/apps/product-a"
SPACE = "hardening-drill"
SECCOMP_PROFILE = ROOT / "ops" / "security" / "parser-seccomp.json"
DOCX_NAMESPACE = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"


class CheckFailure(RuntimeError):
    pass


def minimal_pdf(text: str) -> bytes:
    content = f"BT /F1 12 Tf 20 100 Td ({text}) Tj ET".encode("ascii")
    objects = [
        b"<< /Type /Catalog /Pages 2 0 R >>",
        b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
        (
            b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 300 144] "
            b"/Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>"
        ),
        b"<< /Length " + str(len(content)).encode() + b" >>\nstream\n" + content + b"\nendstream",
        b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
    ]
    output = bytearray(b"%PDF-1.4\n%\xe2\xe3\xcf\xd3\n")
    offsets = [0]
    for number, body in enumerate(objects, 1):
        offsets.append(len(output))
        output.extend(f"{number} 0 obj\n".encode())
        output.extend(body)
        output.extend(b"\nendobj\n")
    xref_offset = len(output)
    output.extend(f"xref\n0 {len(objects) + 1}\n".encode())
    output.extend(b"0000000000 65535 f \n")
    for offset in offsets[1:]:
        output.extend(f"{offset:010d} 00000 n \n".encode())
    output.extend(
        (
            f"trailer\n<< /Size {len(objects) + 1} /Root 1 0 R >>\n"
            f"startxref\n{xref_offset}\n%%EOF\n"
        ).encode()
    )
    return bytes(output)


def docx_bytes(text: str) -> bytes:
    xml = (
        f'<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        f'<w:document xmlns:w="{DOCX_NAMESPACE}"><w:body>'
        f"<w:p><w:r><w:t>{text}</w:t></w:r></w:p>"
        f"</w:body></w:document>"
    ).encode("utf-8")
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w", zipfile.ZIP_DEFLATED) as archive:
        archive.writestr("word/document.xml", xml)
    return buffer.getvalue()


def compressed_zip_bomb() -> bytes:
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as archive:
        archive.writestr("word/document.xml", b"a" * (16 * 1024 * 1024 + 1))
    return buffer.getvalue()


def too_many_entries_docx() -> bytes:
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as archive:
        for index in range(2049):
            archive.writestr(f"entry-{index}.bin", b"")
        archive.writestr("word/document.xml", docx_xml("entry limit marker"))
    return buffer.getvalue()


def docx_xml(text: str) -> bytes:
    return (
        f'<?xml version="1.0" encoding="UTF-8"?>'
        f'<w:document xmlns:w="{DOCX_NAMESPACE}"><w:body>'
        f"<w:p><w:r><w:t>{text}</w:t></w:r></w:p>"
        f"</w:body></w:document>"
    ).encode("utf-8")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--image",
        default="ai-capability-platform-api:latest",
        help="Candidate API image containing this checkout",
    )
    parser.add_argument(
        "--apparmor-profile",
        default="ai-capability-platform-parser",
        help="Loaded host AppArmor profile name",
    )
    parser.add_argument(
        "--skip-apparmor",
        action="store_true",
        help="Explicitly skip AppArmor verification on hosts without AppArmor",
    )
    args = parser.parse_args()

    apparmor = None if args.skip_apparmor else args.apparmor_profile
    suffix = secrets.token_hex(6)
    project = f"file-hardening-{suffix}"
    passwords = {
        "POSTGRES_PASSWORD": secrets.token_hex(24),
        "PLATFORM_DATABASE_RUNTIME_PASSWORD": secrets.token_hex(24),
        "PLATFORM_DATABASE_MIGRATOR_PASSWORD": secrets.token_hex(24),
    }
    env = {
        key: value
        for key, value in os.environ.items()
        if not key.startswith(("PLATFORM_", "COMPOSE_", "SPRING_", "POSTGRES_"))
    }
    env.update(passwords)
    env["FILE_HARDENING_IMAGE"] = args.image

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

    with tempfile.TemporaryDirectory(prefix="pfh-") as folder:
        override = Path(folder) / "compose-hardening-check.yaml"
        override.write_text("""
services:
  api:
    image: ${FILE_HARDENING_IMAGE}
    ports: !override ["127.0.0.1::8080"]
    environment:
      PLATFORM_KNOWLEDGE_PARSER_CONCURRENCY: "1"
  parser:
    image: ${FILE_HARDENING_IMAGE}
  postgres:
    ports: !reset []
    volumes: !reset []
""", encoding="utf-8")
        compose_files = [
            "-f",
            str(ROOT / "compose.yaml"),
            "-f",
            str(ROOT / "compose.parser.yaml"),
        ]
        if apparmor:
            compose_files.extend(["-f", str(ROOT / "compose.parser-apparmor.yaml")])
        compose_files.extend(["-f", str(override)])
        compose_command = [
            "docker",
            "compose",
            "--env-file",
            os.devnull,
            "-p",
            project,
            *compose_files,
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
            compose("down", "--volumes", "--remove-orphans", "--timeout", "8", check=False)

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
                response = urllib.request.urlopen(req, timeout=60)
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
            expected: int | None,
        ) -> tuple[int, dict]:
            boundary = "hardening-check-" + secrets.token_hex(12)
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

        def database_counts() -> tuple[int, int, int]:
            script = (
                'PGPASSWORD="$POSTGRES_PASSWORD" exec psql -X -v ON_ERROR_STOP=1 '
                '-U "$POSTGRES_USER" -d "$POSTGRES_DB" -At -F "|" -c "$1"'
            )
            sql = """
                SELECT (SELECT count(*) FROM knowledge_documents) || '|' ||
                       (SELECT count(*) FROM knowledge_file_objects) || '|' ||
                       (SELECT count(*) FROM knowledge_chunks)
            """.strip()
            value = compose("exec", "-T", "postgres", "sh", "-c", script, "psql", sql).stdout.decode().strip()
            docs, objects, chunks = (int(part) for part in value.split("|"))
            return docs, objects, chunks

        def document_keys(base: str) -> set[str]:
            _, payload, _ = request(base, f"{APP}/knowledge/{SPACE}/documents", 200)
            if not isinstance(payload, list):
                raise CheckFailure("Document listing did not return a JSON array")
            return {item["sourceKey"] for item in payload}

        def metric_sum(text: str, metric: str, result: str | None = None) -> float:
            total = 0.0
            pattern = re.compile(
                rf"^{re.escape(metric)}(?:\{{([^}}]*)\}})?\s+([0-9.eE+-]+)$"
            )
            for line in text.splitlines():
                match = pattern.match(line)
                if not match:
                    continue
                labels = match.group(1) or ""
                if result is not None and f'result="{result}"' not in labels:
                    continue
                total += float(match.group(2))
            return total

        try:
            print("Starting isolated PostgreSQL and parser with seccomp"
                  + (" and AppArmor" if apparmor else "") + " ...")
            compose(
                "up",
                "-d",
                "--no-build",
                "--pull",
                "never",
                "--wait",
                "--wait-timeout",
                "120",
                "postgres",
                "parser",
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
                "120",
                "api",
            )

            parser_container = compose("ps", "-q", "parser").stdout.decode().strip()
            if not parser_container:
                raise CheckFailure("Parser container ID was not found")
            inspected = json.loads(run(["docker", "inspect", parser_container]).stdout)[0]
            host = inspected["HostConfig"]
            config = inspected["Config"]
            security_options = host.get("SecurityOpt") or []
            if not host.get("ReadonlyRootfs"):
                raise CheckFailure("Parser root filesystem is writable")
            if host.get("NetworkMode") != "none":
                raise CheckFailure(f"Parser network mode is {host.get('NetworkMode')!r}")
            if "ALL" not in (host.get("CapDrop") or []):
                raise CheckFailure("Parser container did not drop ALL capabilities")
            if not any(item.startswith("no-new-privileges") for item in security_options):
                raise CheckFailure("Parser no-new-privileges is not enabled")
            if not any(item.startswith("seccomp=") for item in security_options):
                raise CheckFailure("Parser custom seccomp profile is not attached")
            if int(host.get("NanoCpus") or 0) != 2_000_000_000:
                raise CheckFailure(f"Parsers CPU limit is {host.get('NanoCpus')!r}")
            if int(host.get("Memory") or 0) != 1024 * 1024 * 1024:
                raise CheckFailure(f"Parser memory limit is {host.get('Memory')!r}")
            if int(host.get("MemorySwap") or 0) != 1024 * 1024 * 1024:
                raise CheckFailure(f"Parser swap limit is {host.get('MemorySwap')!r}")
            if int(host.get("PidsLimit") or 0) != 128:
                raise CheckFailure(f"Parser PID limit is {host.get('PidsLimit')!r}")
            if not str(config.get("User", "")).startswith("10001:"):
                raise CheckFailure(f"Parser runs as unexpected user {config.get('User')!r}")
            tmpfs = (host.get("Tmpfs") or {}).get("/tmp", "")
            if not all(flag in tmpfs for flag in ("noexec", "nosuid", "nodev", "size=64m")):
                raise CheckFailure(f"Parser /tmp tmpfs is not sufficiently restricted: {tmpfs!r}")
            if apparmor:
                if not any(item == f"apparmor={apparmor}" for item in security_options):
                    raise CheckFailure("Parser AppArmor profile is not attached")
                if inspected.get("AppArmorProfile") != apparmor:
                    raise CheckFailure(
                        f"Parser AppArmorProfile is {inspected.get('AppArmorProfile')!r}, expected {apparmor!r}"
                    )

            seccomp_negative = run(
                [
                    "docker",
                    "run",
                    "--rm",
                    "--network",
                    "none",
                    "--security-opt",
                    f"seccomp={SECCOMP_PROFILE}",
                    "--entrypoint",
                    "python",
                    "python:3.12-slim",
                    "-c",
                    "import socket; socket.socket(socket.AF_INET, socket.SOCK_STREAM)",
                ],
                check=False,
            )
            negative_output = (seccomp_negative.stdout + seccomp_negative.stderr).decode(
                "utf-8", errors="replace"
            )
            if seccomp_negative.returncode == 0 or (
                "Operation not permitted" not in negative_output
                and "PermissionError" not in negative_output
            ):
                raise CheckFailure("Custom seccomp profile did not deny an AF_INET socket")
            if apparmor:
                apparmor_negative = run(
                    [
                        "docker",
                        "run",
                        "--rm",
                        "--network",
                        "none",
                        "--security-opt",
                        f"apparmor={apparmor}",
                        "--entrypoint",
                        "/bin/sh",
                        args.image,
                        "-c",
                        "/usr/bin/id",
                    ],
                    check=False,
                )
                audit_output = (apparmor_negative.stdout + apparmor_negative.stderr).decode(
                    "utf-8", errors="replace"
                )
                if apparmor_negative.returncode == 0 or "Permission denied" not in audit_output:
                    raise CheckFailure("AppArmor profile did not deny an unlisted executable")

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

            request(
                base,
                f"{APP}/admin/knowledge/spaces",
                201,
                json.dumps({"spaceKey": SPACE, "description": "Disposable hardening drill"}).encode(),
                "application/json",
                "POST",
            )

            print("Parsing Markdown, DOCX and PDF under the restricted parser ...")
            upload(base, "base-markdown", "base.md", b"# Hardening baseline\nMarkdown parser marker.", 200)
            upload(base, "base-docx", "base.docx", docx_bytes("DOCX parser marker."), 200)
            upload(base, "base-pdf", "base.pdf", minimal_pdf("PDF parser marker."), 200)
            baseline_counts = database_counts()
            if baseline_counts[0] != 3 or baseline_counts[1] != 3 or baseline_counts[2] < 3:
                raise CheckFailure(f"Baseline documents did not persist once each: {baseline_counts}")

            invalid = upload(base, "invalid-pdf", "invalid.pdf", b"not a pdf", None)
            if invalid[0] != 422 or invalid[1].get("code") != "INVALID_KNOWLEDGE_FILE":
                raise CheckFailure(f"Invalid PDF returned unexpected result: {invalid!r}")

            print("Submitting compressed expansion and text-limit exhaustion inputs ...")
            bomb = upload(base, "zip-bomb", "zip-bomb.docx", compressed_zip_bomb(), None)
            if bomb[0] != 413 or bomb[1].get("code") != "KNOWLEDGE_FILE_TOO_LARGE":
                raise CheckFailure(f"Compressed DOCX bomb returned unexpected result: {bomb!r}")
            entries = upload(base, "too-many-entries", "entries.docx", too_many_entries_docx(), None)
            if entries[0] != 413 or entries[1].get("code") != "KNOWLEDGE_FILE_TOO_LARGE":
                raise CheckFailure(f"ZIP entry limit returned unexpected result: {entries!r}")
            long_text = upload(base, "long-text", "long.txt", b"a" * 1_000_001, None)
            if long_text[0] != 413 or long_text[1].get("code") != "KNOWLEDGE_FILE_TOO_LARGE":
                raise CheckFailure(f"Text limit returned unexpected result: {long_text!r}")
            if database_counts() != baseline_counts:
                raise CheckFailure("Rejected resource-exhaustion uploads persisted partial rows")

            print("Triggering parser slot exhaustion and recovery ...")
            burst_count = 8
            barrier = threading.Barrier(burst_count)
            burst_payload = (b"capacity marker " * 50000)[:800_000]

            def burst(index: int) -> tuple[int, dict]:
                barrier.wait()
                return upload(base, f"burst-{index}", f"burst-{index}.txt", burst_payload, None)

            with concurrent.futures.ThreadPoolExecutor(max_workers=burst_count) as executor:
                burst_results = list(executor.map(burst, range(burst_count)))
            successes = [item for item in burst_results if item[0] == 200]
            busy = [item for item in burst_results if item[0] == 503]
            if not successes or not busy:
                raise CheckFailure(
                    f"Expected both success and PARSER_BUSY outcomes, got {[item[0] for item in burst_results]}"
                )
            if any(item[1].get("code") != "PARSER_BUSY" for item in busy):
                raise CheckFailure("A 503 during the concurrency burst was not PARSER_BUSY")
            after_burst = database_counts()
            if after_burst[0] != baseline_counts[0] + len(successes) or after_burst[1] != baseline_counts[1] + len(successes):
                raise CheckFailure("Busy uploads wrote rows or successful burst uploads were lost")
            _, health, _ = request(base, "/actuator/health", 200)
            if not isinstance(health, dict) or health.get("status") != "UP":
                raise CheckFailure("API health degraded during parser concurrency exhaustion")
            upload(base, "after-busy", "after-busy.md", b"Recovered after busy marker.", 200)
            after_busy = database_counts()
            if after_busy[0] != after_burst[0] + 1 or after_busy[1] != after_burst[1] + 1:
                raise CheckFailure("Parser did not recover after slot exhaustion")

            print("Stopping the parser to verify fail-closed outage behavior ...")
            compose("stop", "-t", "5", "parser")
            _, health, _ = request(base, "/actuator/health", 200)
            if not isinstance(health, dict) or health.get("status") != "UP":
                raise CheckFailure("API health degraded while parser was stopped")
            outage = upload(base, "during-outage", "outage.md", b"Parser outage marker.", None)
            if outage[0] != 503 or outage[1].get("code") != "PARSER_UNAVAILABLE":
                raise CheckFailure(f"Parser outage returned unexpected result: {outage!r}")
            if database_counts() != after_busy:
                raise CheckFailure("Parser outage upload persisted partial rows")
            compose(
                "up",
                "-d",
                "--no-build",
                "--pull",
                "never",
                "--wait",
                "--wait-timeout",
                "90",
                "parser",
            )
            time.sleep(0.5)
            upload(base, "after-outage", "after-outage.md", b"Recovered after outage marker.", 200)
            final_counts = database_counts()
            if final_counts[0] != after_busy[0] + 1 or final_counts[1] != after_busy[1] + 1:
                raise CheckFailure("Parser did not recover after restart")

            expected_documents = {
                "base-markdown",
                "base-docx",
                "base-pdf",
                "after-busy",
                "after-outage",
                *{f"burst-{index}" for index, item in enumerate(burst_results) if item[0] == 200},
            }
            if document_keys(base) != expected_documents:
                raise CheckFailure("Document listing contains unexpected failed or missing files")
            _, search, _ = request(
                base,
                f"{APP}/knowledge/{SPACE}/search",
                200,
                json.dumps({"query": "parser marker", "topK": 20}).encode(),
                "application/json",
            )
            if not isinstance(search, list) or len(search) < 3:
                raise CheckFailure("Parsed baseline documents are not searchable")

            _, _, raw_metrics = request(base, "/actuator/prometheus", 200)
            metrics = raw_metrics.decode("utf-8", errors="replace")
            available = metric_sum(metrics, "knowledge_parser_available")
            if available != 1.0:
                raise CheckFailure(f"Expected one available parser slot after recovery, got {available}")
            rejected = metric_sum(metrics, "knowledge_parser_rejected_total")
            if rejected < len(busy):
                raise CheckFailure("Parser rejection counter did not record PARSER_BUSY responses")
            if metric_sum(metrics, "knowledge_parser_duration_seconds_count", "success") < (
                3 + len(successes) + 2
            ):
                raise CheckFailure("Parser success timer did not record every successful parse")
            if metric_sum(metrics, "knowledge_parser_duration_seconds_count", "KNOWLEDGE_FILE_TOO_LARGE") < 3:
                raise CheckFailure("Parser too-large timer did not record resource-limit rejections")
            if metric_sum(metrics, "knowledge_parser_duration_seconds_count", "INVALID_KNOWLEDGE_FILE") < 1:
                raise CheckFailure("Parser invalid-file timer did not record the invalid PDF")
            if metric_sum(metrics, "knowledge_parser_duration_seconds_count", "PARSER_UNAVAILABLE") < 1:
                raise CheckFailure("Parser unavailable timer did not record the outage")
            if "Operation not permitted" in raw_metrics.decode("utf-8", errors="ignore"):
                raise CheckFailure("Metrics wrongly contain sandbox error text")

            print(
                "PASS: parser is non-root, read-only, cap-drop ALL, no-new-privileges, "
                "network=none, 2 CPU, 1024 MiB, 128 PIDs and noexec/nosuid/nodev tmpfs."
            )
            print(
                "PASS: custom seccomp denied AF_INET sockets"
                + (" and real AppArmor denied unlisted executable access." if apparmor else ".")
            )
            print("PASS: Markdown, DOCX and PDF parsing succeeded under the isolation policy.")
            print(
                "PASS: zip bomb, 2049-entry DOCX and oversized text returned 413 with no partial writes; "
                "API health stayed UP."
            )
            print(
                f"PASS: burst produced {len(successes)} success and {len(busy)} PARSER_BUSY, "
                "recovered without leaked slots, and parser outage/restart remained fail-closed."
            )
            return 0
        except (CheckFailure, OSError) as error:
            logs = compose("logs", "--no-color", "--tail", "50", check=False)
            detail = (logs.stdout + logs.stderr).decode("utf-8", errors="replace")
            print(f"FAIL: {redact(str(error))}", file=sys.stderr)
            if detail.strip():
                print(f"--- compose logs ---\n{redact(detail)[-3500:]}", file=sys.stderr)
            return 1
        finally:
            cleanup()


if __name__ == "__main__":
    sys.exit(main())
