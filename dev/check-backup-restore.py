#!/usr/bin/env python3
"""Run a disposable PostgreSQL backup and destructive restore drill.

The drill builds the current checkout (or uses --image), creates representative
knowledge state through the API, takes a real pg_dump custom archive, mutates
the source database, restores into a fresh PostgreSQL instance, and compares
both instances through the API and database.
"""

import argparse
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
APP = "/api/v1/apps/product-a"
REVOKED_APP = "/api/v1/apps/product-b"
REVOKED_SUBJECT = "local-development:product-b"
SPACE = "recovery-check"
FILE_NAME = "recovery.txt"
FILE_BYTES = b"Stored object recovery marker emerald. Original bytes must survive.\n"


class CheckFailure(RuntimeError):
    pass


def migration_versions() -> list[str]:
    versions = []
    for path in (ROOT / "src/main/resources/db/migration").glob("V*__*.sql"):
        versions.append(path.name[1:].split("__", 1)[0].replace("_", "."))
    if not versions:
        raise CheckFailure("No Flyway migrations were found")
    return sorted(versions, key=lambda value: tuple(int(part) for part in value.split(".")))


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--image", help="Use an already-built candidate image instead of building this checkout")
    args = parser.parse_args()

    project = "backup-restore-" + secrets.token_hex(6)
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
    env["PLATFORM_KNOWLEDGE_EMBEDDING_MODE"] = "stub"
    image = args.image or f"ai-capability-platform-backup-{secrets.token_hex(6)}:local"
    env["RECOVERY_CHECK_IMAGE"] = image
    built_image = args.image is None

    def redact(value: str) -> str:
        for secret in passwords.values():
            value = value.replace(secret, "[redacted]")
        return value

    def command(label: str, argv: list[str], *, stdin=None, stdout=subprocess.PIPE,
                stderr=subprocess.PIPE, binary: bool = False) -> subprocess.CompletedProcess:
        completed = subprocess.run(
            argv, cwd=ROOT, env=env, stdin=stdin, stdout=stdout, stderr=stderr,
            text=not binary, check=False,
        )
        if completed.returncode != 0:
            error_output = completed.stderr or ""
            if isinstance(error_output, bytes):
                error_output = error_output.decode("utf-8", errors="replace")
            tail = redact(str(error_output)).strip()[-2500:]
            raise CheckFailure(f"{label} failed with exit {completed.returncode}" + (f": {tail}" if tail else ""))
        return completed

    with tempfile.TemporaryDirectory(prefix="platform-backup-restore-") as folder:
        work = Path(folder)
        override = work / "compose-recovery.yaml"
        override.write_text("""
services:
  api:
    image: ${RECOVERY_CHECK_IMAGE}
    environment:
      SPRING_APPLICATION_JSON: '{"platform":{"security":{"development-applications":{"product-b":{"admin":true}}}}}'
    ports: !override ["127.0.0.1::8080"]
  postgres:
    ports: !reset []
    volumes: !reset []
  postgres-restore:
    image: ${PLATFORM_POSTGRES_IMAGE:-postgres:18.6}
    init: true
    environment:
      POSTGRES_DB: ai_platform
      POSTGRES_USER: ai_platform_owner
      POSTGRES_PASSWORD: ${POSTGRES_PASSWORD}
      PLATFORM_DATABASE_RUNTIME_PASSWORD: ${PLATFORM_DATABASE_RUNTIME_PASSWORD}
      PLATFORM_DATABASE_MIGRATOR_PASSWORD: ${PLATFORM_DATABASE_MIGRATOR_PASSWORD}
    volumes:
      - postgres-restore-data:/var/lib/postgresql
    healthcheck:
      test: ["CMD-SHELL", "pg_isready -U ai_platform_owner -d ai_platform"]
      interval: 3s
      timeout: 3s
      retries: 30
  api-restore:
    image: ${RECOVERY_CHECK_IMAGE}
    init: true
    depends_on:
      postgres-restore:
        condition: service_healthy
    environment:
      SPRING_APPLICATION_JSON: '{"platform":{"security":{"development-applications":{"product-b":{"admin":true}}}}}'
      SPRING_DATASOURCE_URL: jdbc:postgresql://postgres-restore:5432/ai_platform
      SPRING_DATASOURCE_USERNAME: platform_runtime
      SPRING_DATASOURCE_PASSWORD: ${PLATFORM_DATABASE_RUNTIME_PASSWORD}
      SPRING_FLYWAY_USER: platform_migrator
      SPRING_FLYWAY_PASSWORD: ${PLATFORM_DATABASE_MIGRATOR_PASSWORD}
      SPRING_FLYWAY_CREATE_SCHEMAS: "false"
      SPRING_FLYWAY_SCHEMAS: public
      SPRING_JDBC_TEMPLATE_FETCH_SIZE: "128"
      PLATFORM_SECURITY_MODE: development
      PLATFORM_MODEL_MODE: stub
      PLATFORM_KNOWLEDGE_SCAN_MODE: disabled
      PLATFORM_KNOWLEDGE_EMBEDDING_MODE: stub
      PLATFORM_RUNTIME_WORKER_ENABLED: "false"
    ports: !override ["127.0.0.1::8080"]
volumes:
  postgres-restore-data:
""", encoding="utf-8")

        compose_file = ["-f", "compose.yaml", "-f", str(override)]
        base_command = ["docker", "compose", "--env-file", os.devnull, "-p", project, *compose_file]

        def compose(*compose_args: str, stdin=None, stdout=subprocess.PIPE,
                    stderr=subprocess.PIPE, binary: bool = False) -> subprocess.CompletedProcess:
            return command("docker compose " + compose_args[0], base_command + list(compose_args),
                           stdin=stdin, stdout=stdout, stderr=stderr, binary=binary)

        def compose_logs(*services: str) -> str:
            try:
                result = compose("logs", "--no-color", "--tail", "120", *services)
                return redact((result.stdout or "") + (result.stderr or "")).strip()[-5000:]
            except CheckFailure:
                return ""

        def psql(service: str, sql: str, user: str = "owner") -> str:
            if user == "owner":
                script = (
                    'PGPASSWORD="$POSTGRES_PASSWORD" exec psql -X -v ON_ERROR_STOP=1 '
                    '-U "$POSTGRES_USER" -d "$POSTGRES_DB" -At -F "|" -c "$1"'
                )
            else:
                script = (
                    'PGPASSWORD="$PLATFORM_DATABASE_MIGRATOR_PASSWORD" exec psql -X -v ON_ERROR_STOP=1 '
                    '-U platform_migrator -d "$POSTGRES_DB" -At -F "|" -c "$1"'
                )
            result = compose("exec", "-T", service, "sh", "-c", script, "psql", sql)
            return result.stdout.strip()

        def create_roles(service: str) -> None:
            roles_sql = work / f"{service}-roles.sql"
            roles_sql.write_bytes(b"""
\\getenv runtime_password PLATFORM_DATABASE_RUNTIME_PASSWORD
\\getenv migrator_password PLATFORM_DATABASE_MIGRATOR_PASSWORD
CREATE ROLE platform_runtime LOGIN PASSWORD :'runtime_password' NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOBYPASSRLS;
CREATE ROLE platform_migrator LOGIN PASSWORD :'migrator_password' NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOBYPASSRLS;
GRANT CONNECT ON DATABASE ai_platform TO platform_runtime, platform_migrator;
GRANT CREATE ON DATABASE ai_platform TO platform_migrator;
GRANT USAGE, CREATE ON SCHEMA public TO platform_migrator;
GRANT USAGE ON SCHEMA public TO platform_runtime;
""")
            with roles_sql.open("rb") as roles_file:
                compose(
                    "exec", "-T", service, "psql",
                    "-v", "ON_ERROR_STOP=1",
                    "--username", "ai_platform_owner",
                    "--dbname", "ai_platform",
                    stdin=roles_file,
                    stdout=subprocess.DEVNULL,
                )

        def wait_health(address: str, label: str) -> str:
            base = "http://" + address
            deadline = time.monotonic() + 90
            while time.monotonic() < deadline:
                try:
                    status, payload, _ = request(base, "/actuator/health", 200)
                    if status == 200 and payload.get("status") == "UP":
                        return base
                except (urllib.error.URLError, ConnectionError, TimeoutError, CheckFailure):
                    pass
                time.sleep(0.5)
            logs = compose_logs("api-restore", "postgres-restore") if label == "Restored" else compose_logs("api", "postgres")
            raise CheckFailure(f"{label} API did not become healthy"
                               + (f":\n{logs}" if logs else ""))

        def request(base: str, path: str, expected: int, body: bytes | None = None,
                    content_type: str | None = None, method: str | None = None):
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
                status = response.status
                parsed = None
                if raw:
                    try:
                        parsed = json.loads(raw)
                    except json.JSONDecodeError:
                        parsed = None
            if status != expected:
                code = parsed.get("code") if isinstance(parsed, dict) else None
                raise CheckFailure(f"HTTP {method or 'GET'} {path} returned {status}, expected {expected}"
                                   + (f" ({code})" if code else ""))
            return status, parsed, raw

        def upload(base: str) -> dict:
            boundary = "recovery-" + secrets.token_hex(12)
            body = (
                f"--{boundary}\r\n"
                f'Content-Disposition: form-data; name="file"; filename="{FILE_NAME}"\r\n'
                "Content-Type: text/plain\r\n\r\n"
            ).encode() + FILE_BYTES + f"\r\n--{boundary}--\r\n".encode()
            _, document, _ = request(
                base, f"{APP}/admin/knowledge/{SPACE}/files?sourceKey=stored-file", 200, body,
                f"multipart/form-data; boundary={boundary}",
            )
            return document

        def documents(base: str) -> dict[str, dict]:
            _, rows, _ = request(base, f"{APP}/knowledge/{SPACE}/documents", 200)
            return {row["sourceKey"]: row for row in rows}

        def search(base: str, query: str) -> list[dict]:
            payload = json.dumps({"query": query, "topK": 10}).encode()
            _, rows, _ = request(base, f"{APP}/knowledge/{SPACE}/search", 200, payload, "application/json")
            return rows

        def prometheus(base: str) -> str:
            try:
                with urllib.request.urlopen(base + "/actuator/prometheus", timeout=15) as response:
                    body = response.read().decode("utf-8")
                    if response.status != 200:
                        raise CheckFailure(f"Prometheus metrics returned {response.status}")
                    return body
            except (urllib.error.URLError, TimeoutError) as error:
                raise CheckFailure(f"Prometheus metrics request failed: {error}") from error

        def require_revocation(base: str) -> None:
            _, body, _ = request(base, f"{REVOKED_APP}/knowledge/spaces", 403)
            if not isinstance(body, dict) or body.get("code") != "SUBJECT_ACCESS_REVOKED":
                raise CheckFailure("The restored subject was not denied specifically for revocation")
            request(base, f"{APP}/knowledge/spaces", 200)

        def migrate_to(version: int) -> None:
            # Run exactly the candidate JAR without serving HTTP or scheduling workers.
            compose("run", "--rm", "-T", "--no-deps", "-e", "SPRING_MAIN_WEB_APPLICATION_TYPE=none",
                    "-e", "PLATFORM_RUNTIME_WORKER_ENABLED=false", "-e", f"SPRING_FLYWAY_TARGET={version}", "api")
            applied = psql("postgres", "SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank")
            if applied.splitlines() != [str(i) for i in range(1, version + 1)]:
                raise CheckFailure(f"Did not reach the exact V{version} migration boundary")

        def snapshot(service: str) -> dict:
            decisions = psql(service, """
                SELECT d.decision_id, d.tenant_id, d.application_id, d.subject_id, d.blocked,
                       d.changed_at, d.changed_by, d.reason, d.source, a.audit_id, a.action, a.detail
                FROM platform_subject_access_decisions d
                JOIN platform_audit_events a
                  ON (a.tenant_id, a.application_id, a.resource_id, a.actor)
                   = (d.tenant_id, d.application_id, d.subject_id, d.changed_by)
                WHERE a.resource_type = 'SUBJECT_ACCESS' AND a.action = 'SUBJECT_ACCESS_REVOKED'
                  AND d.blocked AND d.source = 'API' AND d.subject_id = 'local-development:product-b'
                ORDER BY d.decision_id
            """)
            if len(decisions.splitlines()) != 1:
                raise CheckFailure("Missing or duplicate API revocation and audit record")
            idp_events = psql(service, """
                SELECT event_id, source_sequence, event_fingerprint, source, blocked, changed_by, reason
                FROM platform_subject_access_decisions
                WHERE event_id IS NOT NULL
                ORDER BY event_id
            """)
            expected_event = "restore-event-1|7|" + "a" * 64 + "|IDP|t|idp-restore-drill|V16 event restore marker"
            if idp_events != expected_event:
                raise CheckFailure(f"Unexpected V16 IDP event metadata: {idp_events!r}")
            v16_objects = psql(service, """
                SELECT (SELECT count(*) FROM pg_indexes WHERE schemaname = 'public'
                        AND tablename = 'platform_subject_access_decisions'
                        AND indexname IN ('platform_subject_access_idp_event', 'platform_subject_access_effective')),
                       (SELECT count(*) FROM pg_constraint WHERE conname IN (
                        'platform_subject_access_event_fields',
                        'platform_subject_access_event_source',
                        'platform_subject_access_sequence_nonnegative'))
            """)
            if v16_objects != "2|3":
                raise CheckFailure(f"V16 event indexes or constraints are missing: {v16_objects!r}")
            privileges = psql(service, """
                SELECT relrowsecurity, relforcerowsecurity,
                    has_table_privilege('platform_runtime', oid, 'SELECT'),
                    has_table_privilege('platform_runtime', oid, 'INSERT'),
                    has_table_privilege('platform_runtime', oid, 'UPDATE,DELETE,TRUNCATE')
                FROM pg_class WHERE oid = 'platform_subject_access_decisions'::regclass
            """)
            if privileges != "t|t|t|t|f":
                raise CheckFailure("V15 forced RLS or append-only runtime grants are missing")
            if psql(service, """
                    SELECT count(*) FROM knowledge_spaces WHERE space_key = 'legacy-v13'
                    AND description = 'pre-upgrade marker'
                """) != "1" or psql(service, """
                    SELECT count(*) FROM platform_worker_heartbeats WHERE worker_id = 'drill-v14'
                """) != "1":
                raise CheckFailure("V13 or V14 data was lost during upgrade or restore")
            docs = psql(service, """
                SELECT d.source_key, d.status, d.current_revision, r.content_hash,
                       coalesce(array_to_string(d.readers, ','), '<application-wide>')
                FROM knowledge_documents d
                JOIN knowledge_document_revisions r
                  ON r.document_id = d.document_id AND r.revision = d.current_revision
                ORDER BY d.source_key
            """)
            file_row = psql(service, """
                SELECT filename, media_type, object_sha256, octet_length(object_bytes)
                FROM knowledge_file_objects
                ORDER BY created_at
            """)
            counts = psql(service, """
                SELECT (SELECT count(*) FROM knowledge_chunks),
                       (SELECT count(*) FROM knowledge_chunk_embeddings),
                       (SELECT count(*) FROM knowledge_file_objects)
            """)
            history = psql(service, """
                SELECT version || ':' || checksum || ':' || success
                FROM flyway_schema_history
                WHERE version IS NOT NULL
                ORDER BY installed_rank
            """)
            owned_tables = psql(service, """
                SELECT count(*)
                FROM pg_tables t JOIN pg_roles r ON r.oid = (SELECT relowner FROM pg_class c
                    JOIN pg_namespace n ON n.oid = c.relnamespace
                    WHERE n.nspname = t.schemaname AND c.relname = t.tablename)
                WHERE t.schemaname = 'public' AND r.rolname = 'platform_migrator'
            """)
            runtime_functions = psql(service, """
                SELECT count(*)
                FROM pg_proc p
                JOIN pg_namespace n ON n.oid = p.pronamespace
                WHERE n.nspname = 'public'
                  AND p.proname IN ('platform_runtime_work_metrics', 'platform_runtime_worker_metrics')
            """)
            return {"docs": docs, "file": file_row, "counts": counts,
                    "history": history, "owned_tables": owned_tables,
                    "runtime_functions": runtime_functions, "decisions": decisions,
                    "idp_events": idp_events, "v16_objects": v16_objects}

        cleaned_up = False

        def cleanup_resources() -> None:
            errors = []
            cleanup = subprocess.run(
                base_command + ["down", "--volumes", "--remove-orphans", "--timeout", "5"],
                cwd=ROOT, env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                text=True, check=False,
            )
            if cleanup.returncode != 0:
                errors.append(f"Compose cleanup returned {cleanup.returncode}: "
                              f"{redact(cleanup.stderr or '').strip()[-1200:]}")
            if built_image:
                exists = subprocess.run(
                    ["docker", "image", "inspect", image], cwd=ROOT, env=env,
                    stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=False,
                )
                if exists.returncode == 0:
                    removed = subprocess.run(
                        ["docker", "image", "rm", "-f", image], cwd=ROOT, env=env,
                        stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, check=False,
                    )
                    if removed.returncode != 0:
                        errors.append(f"Image cleanup returned {removed.returncode}: "
                                      f"{redact(removed.stderr or '').strip()[-1200:]}")
            if errors:
                raise CheckFailure("; ".join(errors))

        try:
            if built_image:
                print(f"Building isolated candidate image {image} ...")
                command("docker build", ["docker", "build", "--pull=false", "-t", image, "."])

            print("Starting source API and PostgreSQL ...")
            compose("up", "-d", "--no-build", "--pull", "never", "--wait", "postgres")
            create_roles("postgres")
            migrate_to(13)
            psql("postgres", """
                INSERT INTO knowledge_spaces(tenant_id, application_id, space_key, description, created_by)
                VALUES ('local-development-tenant', 'product-a', 'legacy-v13', 'pre-upgrade marker', 'drill')
            """, "migrator")
            migrate_to(14)
            psql("postgres", """
                INSERT INTO platform_worker_heartbeats(worker_id, worker_kind, last_seen_at)
                VALUES ('drill-v14', 'run', clock_timestamp() - interval '2 hours')
            """, "migrator")
            try:
                compose("up", "-d", "--no-build", "--pull", "never", "--wait", "api")
            except CheckFailure as error:
                logs = compose_logs("postgres", "api")
                raise CheckFailure(str(error) + (f"\n{logs}" if logs else "")) from error
            source_address = compose("port", "api", "8080").stdout.strip()
            if not source_address.startswith("127.0.0.1:"):
                raise CheckFailure("Source API must bind to a loopback-only dynamic port")
            source = wait_health(source_address, "Source")
            request(source, f"{REVOKED_APP}/knowledge/spaces", 200)
            _, decision, _ = request(source, f"{REVOKED_APP}/admin/access/subjects/{REVOKED_SUBJECT}", 200,
                                     b'{"blocked":true,"reason":"Recovery test"}', "application/json", "PUT")
            if decision.get("blocked") is not True or decision.get("subject") != REVOKED_SUBJECT:
                raise CheckFailure("Failed to revoke the isolated product-b subject")
            require_revocation(source)

            request(source, f"{APP}/admin/knowledge/spaces", 201,
                    json.dumps({"spaceKey": SPACE, "description": "Disposable recovery drill"}).encode(),
                    "application/json")

            def create_document(source_key: str, title: str, content: str, restricted: bool = False) -> dict:
                suffix = "?restricted=true" if restricted else ""
                _, document, _ = request(
                    source, f"{APP}/admin/knowledge/{SPACE}/documents{suffix}", 200,
                    json.dumps({"sourceKey": source_key, "title": title,
                                "sourceUri": "", "content": content}).encode(),
                    "application/json",
                )
                return document

            handbook = create_document(
                "handbook", "Handbook", "The refund window is fourteen days. Backup marker amber."
            )
            durable = create_document(
                "durable", "Durable policy", "Original durable policy marker amber."
            )
            hidden = create_document(
                "acl-hidden", "Restricted policy", "Restricted ACL marker violet.", restricted=True
            )
            request(source, f"{APP}/admin/knowledge/{SPACE}/documents/{hidden['documentId']}/acl", 204,
                    json.dumps({"applicationWide": False, "readers": ["recovery-reviewer"]}).encode(),
                    "application/json", method="PUT")
            uploaded = upload(source)
            if uploaded["sourceKey"] != "stored-file":
                raise CheckFailure("File upload returned an unexpected source key")

            embedded = 0
            for _ in range(20):
                _, batch, _ = request(source, f"{APP}/admin/knowledge/{SPACE}/embeddings", 200,
                                      b"", None, method="POST")
                embedded += batch["inserted"]
                if not batch["hasMore"]:
                    break
            else:
                raise CheckFailure("Embedding batches did not converge")

            visible_source = documents(source)
            if set(visible_source) != {"handbook", "durable", "stored-file"}:
                raise CheckFailure(f"Unexpected creator-visible documents before backup: {sorted(visible_source)}")
            if {row["sourceKey"] for row in search(source, "amber")} != {"handbook", "durable"}:
                raise CheckFailure("Expected both amber documents before backup")
            if [row["sourceKey"] for row in search(source, "emerald")] != ["stored-file"]:
                raise CheckFailure("Expected uploaded file in search before backup")
            if search(source, "violet"):
                raise CheckFailure("Revoked document leaked through search before backup")
            _, _, baseline_file = request(
                source, f"{APP}/knowledge/{SPACE}/documents/{uploaded['documentId']}/file", 200
            )
            if baseline_file != FILE_BYTES:
                raise CheckFailure("Downloaded bytes differ before backup")

            psql("postgres", """
                INSERT INTO platform_subject_access_decisions
                    (tenant_id, application_id, subject_id, blocked, source, changed_by, reason,
                     event_id, source_sequence, event_fingerprint)
                VALUES ('local-development-tenant', 'product-b', 'local-development:product-b',
                        true, 'IDP', 'idp-restore-drill', 'V16 event restore marker',
                        'restore-event-1', 7, repeat('a', 64))
            """, "migrator")
            _, spaces, _ = request(source, f"{APP}/knowledge/spaces", 200)
            baseline_generation = next(row["activeIndexRevision"] for row in spaces if row["spaceKey"] == SPACE)
            baseline_snapshot = snapshot("postgres")
            history_versions = [row.split(":", 1)[0] for row in baseline_snapshot["history"].splitlines()]
            expected_history = migration_versions()
            if history_versions != expected_history:
                raise CheckFailure(f"Unexpected Flyway history before backup: {history_versions}")
            if int(baseline_snapshot["owned_tables"]) == 0:
                raise CheckFailure("No schema objects are owned by platform_migrator")
            if baseline_snapshot["runtime_functions"] != "2":
                raise CheckFailure("Runtime operational metrics functions are missing before backup")

            dump_path = work / "platform.dump"
            dump_script = (
                'PGPASSWORD="$POSTGRES_PASSWORD" exec pg_dump -U "$POSTGRES_USER" '
                '-d "$POSTGRES_DB" --format=custom'
            )
            print("Creating PostgreSQL custom-format backup ...")
            with dump_path.open("wb") as dump_file:
                command("pg_dump", base_command + [
                    "exec", "-T", "postgres", "sh", "-c", dump_script
                ], stdout=dump_file, binary=True)
            if dump_path.stat().st_size == 0:
                raise CheckFailure("pg_dump produced an empty archive")
            with dump_path.open("rb") as dump_file:
                listed = compose(
                    "exec", "-T", "postgres", "sh", "-c", "exec pg_restore --list",
                    stdin=dump_file, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                ).stdout
            for required in ("flyway_schema_history", "knowledge_documents", "knowledge_file_objects",
                             "knowledge_chunk_embeddings", "platform_worker_heartbeats",
                             "platform_runtime_work_metrics", "platform_runtime_worker_metrics",
                             "platform_subject_access_decisions", "platform_audit_events"):
                if required not in listed:
                    raise CheckFailure(f"Backup archive is missing {required}")
            print(f"Backup archive verified ({dump_path.stat().st_size} bytes, {embedded} embeddings).")

            print("Mutating source after backup ...")
            # Simulate an IdP restore on the source only, after taking the backup.
            psql("postgres", """
                INSERT INTO platform_subject_access_decisions
                    (tenant_id, application_id, subject_id, blocked, source, changed_by)
                VALUES ('local-development-tenant', 'product-b', 'local-development:product-b',
                        false, 'IDP', 'drill')
            """, "migrator")
            request(source, f"{REVOKED_APP}/knowledge/spaces", 200)
            request(source, f"{APP}/admin/knowledge/{SPACE}/documents/handbook", 204, method="DELETE")
            create_document(
                "durable", "Durable policy", "Mutated after backup marker cobalt."
            )
            source_after = documents(source)
            if "handbook" in source_after or source_after["durable"]["revision"] != 2:
                raise CheckFailure("Source mutation was not applied")
            if [row["sourceKey"] for row in search(source, "cobalt")] != ["durable"]:
                raise CheckFailure("Source search did not reflect the post-backup mutation")
            _, source_spaces, _ = request(source, f"{APP}/knowledge/spaces", 200)
            source_generation = next(row["activeIndexRevision"] for row in source_spaces if row["spaceKey"] == SPACE)
            if source_generation <= baseline_generation:
                raise CheckFailure("Source index generation did not advance after mutations")

            print("Restoring backup into a fresh PostgreSQL instance ...")
            compose("up", "-d", "--no-build", "--pull", "never", "--wait", "postgres-restore")
            create_roles("postgres-restore")
            restore_script = (
                'PGPASSWORD="$POSTGRES_PASSWORD" exec pg_restore -U "$POSTGRES_USER" '
                '-d "$POSTGRES_DB" --exit-on-error --single-transaction'
            )
            with dump_path.open("rb") as dump_file:
                compose("exec", "-T", "postgres-restore", "sh", "-c", restore_script,
                        stdin=dump_file, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE)

            restored_snapshot = snapshot("postgres-restore")
            if restored_snapshot["decisions"] != baseline_snapshot["decisions"]:
                raise CheckFailure("V15 revocation or audit history differs from backup point")
            if (restored_snapshot["idp_events"] != baseline_snapshot["idp_events"]
                    or restored_snapshot["v16_objects"] != baseline_snapshot["v16_objects"]):
                raise CheckFailure("V16 IDP event metadata, indexes or constraints differ from backup point")
            if restored_snapshot["history"] != baseline_snapshot["history"]:
                raise CheckFailure("Flyway history differs after restore")
            if restored_snapshot["owned_tables"] != baseline_snapshot["owned_tables"]:
                raise CheckFailure("Restored table ownership differs from source")
            if restored_snapshot["runtime_functions"] != baseline_snapshot["runtime_functions"]:
                raise CheckFailure("Restored runtime operational metrics functions differ from source")
            if restored_snapshot["counts"] != baseline_snapshot["counts"]:
                raise CheckFailure("Restored chunk, embedding or object counts differ from backup point")
            if restored_snapshot["docs"] != baseline_snapshot["docs"]:
                raise CheckFailure("Restored document revisions or ACLs differ from backup point")
            if restored_snapshot["file"] != baseline_snapshot["file"]:
                raise CheckFailure("Restored file metadata differs from backup point")

            print("Starting API against restored PostgreSQL ...")
            compose("up", "--no-build", "--pull", "never", "--wait", "api-restore")
            restored_address = compose("port", "api-restore", "8080").stdout.strip()
            if not restored_address.startswith("127.0.0.1:"):
                raise CheckFailure("Restored API must bind to a loopback-only dynamic port")
            restored = wait_health(restored_address, "Restored")
            require_revocation(restored)
            request(source, f"{REVOKED_APP}/knowledge/spaces", 200)
            restored_metrics = prometheus(restored)
            if "platform_work_metrics_up 1" not in restored_metrics:
                raise CheckFailure("Restored API could not read V14 operational metrics")

            _, restored_spaces, _ = request(restored, f"{APP}/knowledge/spaces", 200)
            restored_generation = next(row["activeIndexRevision"] for row in restored_spaces
                                       if row["spaceKey"] == SPACE)
            if restored_generation != baseline_generation:
                raise CheckFailure("Restored active index generation differs from backup point")

            restored_docs = documents(restored)
            if set(restored_docs) != {"handbook", "durable", "stored-file"}:
                raise CheckFailure(f"Unexpected visible documents after restore: {sorted(restored_docs)}")
            if restored_docs["handbook"]["documentId"] != handbook["documentId"]:
                raise CheckFailure("Restored handbook identity differs")
            if restored_docs["durable"]["revision"] != 1 or restored_docs["durable"]["contentHash"] != durable["contentHash"]:
                raise CheckFailure("Restored durable revision does not match backup point")
            if {row["sourceKey"] for row in search(restored, "amber")} != {"handbook", "durable"}:
                raise CheckFailure("Restored search lost backed-up documents")
            if [row["sourceKey"] for row in search(restored, "emerald")] != ["stored-file"]:
                raise CheckFailure("Restored search lost the backed-up file document")
            if search(restored, "cobalt"):
                raise CheckFailure("Restore unexpectedly contains a post-backup mutation")
            if search(restored, "violet"):
                raise CheckFailure("Restored ACL leaked a revoked document into search")
            _, _, restored_file = request(
                restored, f"{APP}/knowledge/{SPACE}/documents/{uploaded['documentId']}/file", 200
            )
            if restored_file != FILE_BYTES or restored_file != baseline_file:
                raise CheckFailure("Restored original file bytes differ from backup")

            post_restore_source = snapshot("postgres")
            if post_restore_source["docs"] == restored_snapshot["docs"]:
                raise CheckFailure("Source and restored databases are not observably distinct")
            if "handbook|DELETED" not in post_restore_source["docs"]:
                raise CheckFailure("Source no longer records the post-backup deletion")
            if "durable|ACTIVE|2|" not in post_restore_source["docs"]:
                raise CheckFailure("Source no longer records the post-backup revision")
            if "acl-hidden|ACTIVE|1|" not in restored_snapshot["docs"] or "recovery-reviewer" not in restored_snapshot["docs"]:
                raise CheckFailure("Restored ACL state was not preserved")
            if int(restored_snapshot["counts"].split("|")[1]) <= 0:
                raise CheckFailure("No embeddings were preserved in the restore")

            print("PASS: pg_dump archive created and verified with pg_restore.")
            print("PASS: source mutations are visible only on the source instance.")
            print(f"PASS: fresh PostgreSQL restored Flyway V1-V{expected_history[-1]} history, "
                  "schema ownership and ACL state.")
            print("PASS: restored API exported healthy V14 operational metrics.")
            print("PASS: V13/V14 data survived upgrades. V15 restored revocation returned 403, "
                  "source returned 200, and audit, RLS and runtime grants were preserved. "
                  "V16 IDP event metadata, unique index, effective-decision index and constraints survived.")
            print("PASS: restored API serves original content, file bytes, index generation, embeddings and search.")
            cleanup_resources()
            cleaned_up = True
            print("PASS: disposable containers, networks, volumes and candidate image were cleaned up.")
            return 0
        finally:
            if not cleaned_up:
                try:
                    cleanup_resources()
                except CheckFailure as cleanup_error:
                    print(f"WARNING: {cleanup_error}", file=sys.stderr)


if __name__ == "__main__":
    try:
        sys.exit(main())
    except CheckFailure as error:
        print(f"FAIL: {error}", file=sys.stderr)
        sys.exit(1)
