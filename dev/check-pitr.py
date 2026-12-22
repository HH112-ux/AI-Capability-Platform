#!/usr/bin/env python3
"""Run a disposable WAL/PITR recovery drill with pgvector.

The drill uses an ephemeral Docker network, named volumes and a random database
password. It never reads .env or real credentials and removes every temporary
container, volume and network before exiting.
"""

import argparse
import os
import secrets
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
MIGRATION_DIR = ROOT / "src" / "main" / "resources" / "db" / "migration"
SPACE_ID = "00000000-0000-0000-0000-000000000001"
REVISION_ID = "00000000-0000-0000-0000-000000000010"
DOCUMENT_IDS = [
    "00000000-0000-0000-0000-000000000101",
    "00000000-0000-0000-0000-000000000102",
    "00000000-0000-0000-0000-000000000103",
]
DOCUMENT_REVISION_IDS = [
    "00000000-0000-0000-0000-000000000201",
    "00000000-0000-0000-0000-000000000202",
    "00000000-0000-0000-0000-000000000203",
]
CHUNK_IDS = [
    "00000000-0000-0000-0000-000000000301",
    "00000000-0000-0000-0000-000000000302",
    "00000000-0000-0000-0000-000000000303",
]
FILE_HEX = b"pitr-file-bytes-must-survive".hex()


class CheckFailure(RuntimeError):
    pass


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--image",
        default="platform-pgvector:18.6",
        help="PostgreSQL 18 image with pgvector installed (default: platform-pgvector:18.6)",
    )
    args = parser.parse_args()

    suffix = secrets.token_hex(6)
    network = f"pitr-{suffix}-network"
    primary = f"pitr-{suffix}-primary"
    restore = f"pitr-{suffix}-restore"
    primary_volume = f"pitr-{suffix}-primary-data"
    archive_volume = f"pitr-{suffix}-wal-archive"
    restore_volume = f"pitr-{suffix}-restore-data"
    migrations_volume = f"pitr-{suffix}-migrations"
    seed_container = f"pitr-{suffix}-migration-seed"
    database_password = secrets.token_hex(24)
    env = {
        key: value
        for key, value in os.environ.items()
        if not key.startswith(("PLATFORM_", "COMPOSE_", "SPRING_", "POSTGRES_", "PG"))
    }
    env["POSTGRES_PASSWORD"] = database_password
    env["PGPASSWORD"] = database_password
    env["FLYWAY_URL"] = "jdbc:postgresql://primary:5432/ai_platform"
    env["FLYWAY_USER"] = "postgres"
    env["FLYWAY_PASSWORD"] = database_password
    env["FLYWAY_LOCATIONS"] = "filesystem:/flyway/sql"
    env["FLYWAY_CONNECT_RETRIES"] = "30"

    def redact(value: str) -> str:
        return value.replace(database_password, "[redacted]")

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
            stderr = completed.stderr.decode("utf-8", errors="replace").strip()[-2500:]
            stdout = completed.stdout.decode("utf-8", errors="replace").strip()[-500:]
            detail = redact("\n".join(part for part in (stderr, stdout) if part))
            name = label or " ".join(argv[:3])
            raise CheckFailure(f"{name} exited {completed.returncode}: {detail}")
        return completed

    def docker_exec(service: str, sql: str, *, check: bool = True) -> str:
        completed = run(
            [
                "docker",
                "exec",
                "-i",
                service,
                "psql",
                "-X",
                "-v",
                "ON_ERROR_STOP=1",
                "-U",
                "postgres",
                "-d",
                "ai_platform",
                "-At",
                "-F",
                "|",
                "-c",
                sql,
            ],
            check=check,
            label=f"psql({service})",
        )
        return completed.stdout.decode("utf-8", errors="replace").strip()

    def container_running(name: str) -> bool:
        inspected = run(
            ["docker", "inspect", "--format", "{{.State.Running}}", name],
            check=False,
        )
        return inspected.returncode == 0 and inspected.stdout.strip() == b"true"

    def wait_ready(service: str, *, timeout: float = 60) -> None:
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            if not container_running(service):
                raise CheckFailure(f"{service} exited before becoming ready")
            ready = run(
                [
                    "docker",
                    "exec",
                    service,
                    "pg_isready",
                    "-U",
                    "postgres",
                    "-d",
                    "ai_platform",
                ],
                check=False,
            )
            if ready.returncode == 0:
                return
            time.sleep(0.3)
        raise CheckFailure(f"{service} did not become ready within {timeout:.0f}s")

    def wait_query_ready(service: str, *, timeout: float = 30) -> None:
        deadline = time.monotonic() + timeout
        previous_ok = False
        while time.monotonic() < deadline:
            if not container_running(service):
                raise CheckFailure(f"{service} exited before accepting queries")
            checked = run(
                [
                    "docker",
                    "exec",
                    service,
                    "psql",
                    "-X",
                    "-U",
                    "postgres",
                    "-d",
                    "ai_platform",
                    "-At",
                    "-c",
                    "SELECT 1",
                ],
                check=False,
            )
            if checked.returncode == 0 and checked.stdout.strip() == b"1":
                if previous_ok:
                    return
                previous_ok = True
            else:
                previous_ok = False
            time.sleep(0.3)
        raise CheckFailure(f"{service} did not stay query-ready within {timeout:.0f}s")

    def volume_usage_kib(volume: str, directory: str) -> tuple[int, int]:
        completed = run(
            [
                "docker",
                "run",
                "--rm",
                "--entrypoint",
                "sh",
                "-v",
                f"{volume}:{directory}",
                args.image,
                "-c",
                f"files=$(find {directory} -type f | wc -l); kib=$(du -sk {directory} | awk '{{print $1}}'); "
                "printf '%s|%s' \"$files\" \"$kib\"",
            ],
            label=f"usage({volume})",
        )
        text = completed.stdout.decode().strip()
        files, kib = text.split("|", 1)
        return int(files), int(kib)

    def cleanup() -> None:
        for container in (restore, primary, seed_container):
            run(["docker", "rm", "-f", container], check=False)
        for volume in (restore_volume, archive_volume, primary_volume, migrations_volume):
            run(["docker", "volume", "rm", "-f", volume], check=False)
        run(["docker", "network", "rm", network], check=False)

    def diagnose() -> None:
        for container in (restore, primary):
            if run(["docker", "inspect", container], check=False).returncode == 0:
                logs = run(
                    ["docker", "logs", "--tail", "80", container],
                    check=False,
                )
                detail = (logs.stdout + logs.stderr).decode("utf-8", errors="replace").strip()
                if detail:
                    print(f"--- {container} logs ---\n{redact(detail)[-4000:]}", file=sys.stderr)
        ownership = run(
            [
                "docker",
                "run",
                "--rm",
                "--entrypoint",
                "sh",
                "-v",
                f"{restore_volume}:/var/lib/postgresql",
                "-v",
                f"{archive_volume}:/archive:ro",
                args.image,
                "-c",
                'id; stat -c "%a %u:%g %n" /var/lib/postgresql/18/docker '
                '/var/lib/postgresql/18/docker/pg_wal /archive 2>&1; '
                "ls -la /var/lib/postgresql/18/docker/pg_wal 2>&1 | tail -30; "
                "ls -la /archive 2>&1 | tail -20; "
                "mount | grep -E 'postgresql|/archive'",
            ],
            check=False,
        )
        ownership_output = (ownership.stdout + ownership.stderr).decode(
            "utf-8", errors="replace"
        ).strip()
        if ownership_output:
            print(f"--- restore volume diagnostics ---\n{ownership_output}", file=sys.stderr)

    try:
        image = run(
            ["docker", "image", "inspect", args.image, "--format", "{{.Id}}"],
            label="docker image inspect",
        ).stdout.decode().strip()
        migrations = sorted(
            MIGRATION_DIR.glob("V*__*.sql"),
            key=lambda path: int(path.name.split("__", 1)[0][1:]),
        )
        if len(migrations) < 15 or [int(path.name.split("__", 1)[0][1:]) for path in migrations] != list(range(1, len(migrations) + 1)):
            raise CheckFailure("Expected contiguous migrations including V14 and V15")

        print(f"Using image {args.image} ({image}) with isolated network {network} ...")
        run(["docker", "network", "create", network], label="docker network create")
        for volume in (primary_volume, archive_volume, restore_volume, migrations_volume):
            run(["docker", "volume", "create", volume], label=f"docker volume create {volume}")
        run(
            [
                "docker",
                "run",
                "--rm",
                "--entrypoint",
                "sh",
                "-v",
                f"{archive_volume}:/archive",
                args.image,
                "-c",
                "chown postgres:postgres /archive && chmod 700 /archive",
            ],
            label="prepare archive volume",
        )

        print("Starting primary with WAL archiving ...")
        run(
            [
                "docker",
                "create",
                "--name",
                primary,
                "--network",
                network,
                "--network-alias",
                "primary",
                "-v",
                f"{primary_volume}:/var/lib/postgresql",
                "-v",
                f"{archive_volume}:/archive",
                "-e",
                "POSTGRES_PASSWORD",
                "-e",
                "POSTGRES_DB=ai_platform",
                "-e",
                "POSTGRES_USER=postgres",
                "-e",
                "WAL_ARCHIVE_DIRECTORY=/archive",
                "-e",
                "WAL_ARCHIVE_REQUIRE_OFFSITE=false",
                args.image,
                "-c",
                "wal_level=replica",
                "-c",
                "archive_mode=on",
                "-c",
                "archive_timeout=1",
                "-c",
                "archive_command=/usr/local/bin/archive-wal.sh %p %f",
                "-c",
                "max_wal_senders=10",
            ],
            label="create primary",
        )
        run(
            [
                "docker",
                "cp",
                str(ROOT / "ops" / "backup" / "archive-wal.sh"),
                f"{primary}:/usr/local/bin/archive-wal.sh",
            ],
            label="install WAL archive script",
        )
        run(["docker", "start", primary], label="start primary")
        wait_ready(primary)
        wait_query_ready(primary)
        run(
            [
                "docker",
                "exec",
                primary,
                "sh",
                "-c",
                'printf "\\nhost replication all all scram-sha-256\\n" >> "$PGDATA/pg_hba.conf"',
            ],
            label="allow replication from isolated network",
        )
        docker_exec(primary, "SELECT pg_reload_conf()")

        docker_exec(primary, "CREATE EXTENSION vector WITH SCHEMA public")
        docker_exec(
            primary,
            "CREATE ROLE platform_runtime NOLOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOBYPASSRLS; "
            "CREATE ROLE platform_migrator NOLOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOBYPASSRLS; "
            "GRANT CONNECT ON DATABASE ai_platform TO platform_runtime, platform_migrator; "
            "GRANT CREATE ON DATABASE ai_platform TO platform_migrator; "
            "GRANT USAGE, CREATE ON SCHEMA public TO platform_migrator; "
            "GRANT USAGE ON SCHEMA public TO platform_runtime",
        )
        source_vector_version = docker_exec(
            primary, "SELECT extversion FROM pg_extension WHERE extname = 'vector'"
        )
        if not source_vector_version:
            raise CheckFailure("pgvector extension was not installed on the source")

        print(f"Applying Flyway V1 through V{len(migrations)} schema ...")
        run(
            [
                "docker",
                "create",
                "--name",
                seed_container,
                "--entrypoint",
                "true",
                "-v",
                f"{migrations_volume}:/flyway/sql",
                args.image,
            ],
            label="create migration seed",
        )
        run(
            ["docker", "cp", f"{MIGRATION_DIR}/.", f"{seed_container}:/flyway/sql"],
            label="copy migrations",
        )
        run(["docker", "rm", "-f", seed_container], label="remove migration seed")
        run(
            [
                "docker",
                "run",
                "--rm",
                "--network",
                network,
                "-v",
                f"{migrations_volume}:/flyway/sql:ro",
                "-e",
                "FLYWAY_URL",
                "-e",
                "FLYWAY_USER",
                "-e",
                "FLYWAY_PASSWORD",
                "-e",
                "FLYWAY_LOCATIONS",
                "-e",
                "FLYWAY_CONNECT_RETRIES",
                "flyway/flyway:10",
                "migrate",
            ],
            label="flyway migrate",
        )

        history_sql = ("SELECT version, checksum, success FROM flyway_schema_history "
                       "WHERE version IS NOT NULL ORDER BY installed_rank")
        source_history = docker_exec(primary, history_sql)
        if [row.split("|")[0] for row in source_history.splitlines()] != [str(n) for n in range(1, len(migrations) + 1)] or not all(
                row.endswith("|t") for row in source_history.splitlines()):
            raise CheckFailure("Unexpected source Flyway history")

        fixture = f"""
INSERT INTO platform_tenants(tenant_id, display_name)
VALUES ('pitr-tenant', 'PITR Recovery Drill');
INSERT INTO platform_applications(tenant_id, application_id, display_name)
VALUES ('pitr-tenant', 'pitr-app', 'PITR Recovery Drill App');
INSERT INTO platform_subject_access_decisions
    (tenant_id, application_id, subject_id, blocked, source, changed_by, reason,
     event_id, source_sequence, event_fingerprint)
VALUES ('pitr-tenant', 'pitr-app', 'pitr-event-subject', true, 'IDP', 'pitr-drill',
        'PITR event marker', 'pitr-event-1', 42, repeat('b', 64));
INSERT INTO knowledge_spaces(space_id, tenant_id, application_id, space_key, created_by)
VALUES ('{SPACE_ID}', 'pitr-tenant', 'pitr-app', 'pitr-space', 'pitr-drill');
INSERT INTO knowledge_index_revisions(
    index_revision_id, tenant_id, application_id, space_id, revision, status, created_by, activated_at)
VALUES ('{REVISION_ID}', 'pitr-tenant', 'pitr-app', '{SPACE_ID}', 1, 'ACTIVE', 'pitr-drill', clock_timestamp());
UPDATE knowledge_spaces SET active_index_revision_id = '{REVISION_ID}' WHERE space_id = '{SPACE_ID}';
INSERT INTO knowledge_documents(
    document_id, tenant_id, application_id, space_id, source_key, title, created_by, readers)
VALUES
    ('{DOCUMENT_IDS[0]}', 'pitr-tenant', 'pitr-app', '{SPACE_ID}', 'vector-alpha', 'Vector Alpha', 'pitr-drill', NULL),
    ('{DOCUMENT_IDS[1]}', 'pitr-tenant', 'pitr-app', '{SPACE_ID}', 'vector-beta', 'Vector Beta', 'pitr-drill', NULL),
    ('{DOCUMENT_IDS[2]}', 'pitr-tenant', 'pitr-app', '{SPACE_ID}', 'acl-gamma', 'ACL Gamma', 'pitr-drill', ARRAY['pitr-reviewer']);
INSERT INTO knowledge_document_revisions(
    document_revision_id, tenant_id, application_id, document_id, revision, content_text, content_hash, created_by)
VALUES
    ('{DOCUMENT_REVISION_IDS[0]}', 'pitr-tenant', 'pitr-app', '{DOCUMENT_IDS[0]}', 1,
     'vector alpha marker', encode(sha256(convert_to('vector alpha marker', 'UTF8')), 'hex'), 'pitr-drill'),
    ('{DOCUMENT_REVISION_IDS[1]}', 'pitr-tenant', 'pitr-app', '{DOCUMENT_IDS[1]}', 1,
     'vector beta marker', encode(sha256(convert_to('vector beta marker', 'UTF8')), 'hex'), 'pitr-drill'),
    ('{DOCUMENT_REVISION_IDS[2]}', 'pitr-tenant', 'pitr-app', '{DOCUMENT_IDS[2]}', 1,
     'restricted gamma marker', encode(sha256(convert_to('restricted gamma marker', 'UTF8')), 'hex'), 'pitr-drill');
UPDATE knowledge_documents d
SET current_revision = 1
FROM knowledge_document_revisions r
WHERE r.document_id = d.document_id AND r.revision = 1;
INSERT INTO knowledge_chunks(
    chunk_id, tenant_id, application_id, index_revision_id, document_id, document_revision_id,
    ordinal, content_text, start_offset, end_offset)
VALUES
    ('{CHUNK_IDS[0]}', 'pitr-tenant', 'pitr-app', '{REVISION_ID}', '{DOCUMENT_IDS[0]}', '{DOCUMENT_REVISION_IDS[0]}',
     1, 'vector alpha marker', 0, 19),
    ('{CHUNK_IDS[1]}', 'pitr-tenant', 'pitr-app', '{REVISION_ID}', '{DOCUMENT_IDS[1]}', '{DOCUMENT_REVISION_IDS[1]}',
     1, 'vector beta marker', 0, 18),
    ('{CHUNK_IDS[2]}', 'pitr-tenant', 'pitr-app', '{REVISION_ID}', '{DOCUMENT_IDS[2]}', '{DOCUMENT_REVISION_IDS[2]}',
     1, 'restricted gamma marker', 0, 23);
INSERT INTO knowledge_index_documents(
    tenant_id, application_id, index_revision_id, document_id, document_revision_id, chunk_index_id)
VALUES
    ('pitr-tenant', 'pitr-app', '{REVISION_ID}', '{DOCUMENT_IDS[0]}', '{DOCUMENT_REVISION_IDS[0]}', '{REVISION_ID}'),
    ('pitr-tenant', 'pitr-app', '{REVISION_ID}', '{DOCUMENT_IDS[1]}', '{DOCUMENT_REVISION_IDS[1]}', '{REVISION_ID}'),
    ('pitr-tenant', 'pitr-app', '{REVISION_ID}', '{DOCUMENT_IDS[2]}', '{DOCUMENT_REVISION_IDS[2]}', '{REVISION_ID}');
INSERT INTO knowledge_file_objects(
    tenant_id, application_id, document_id, revision, filename, media_type,
    object_sha256, object_bytes, created_by)
VALUES (
    'pitr-tenant', 'pitr-app', '{DOCUMENT_IDS[1]}', 1, 'pitr.bin', 'application/octet-stream',
    encode(sha256(decode('{FILE_HEX}', 'hex')), 'hex'), decode('{FILE_HEX}', 'hex'), 'pitr-drill');
INSERT INTO knowledge_chunk_embeddings(tenant_id, application_id, chunk_id, model_id, embedding)
VALUES
    ('pitr-tenant', 'pitr-app', '{CHUNK_IDS[0]}', 'pitr-embedding',
     ARRAY(SELECT CASE WHEN i = 1 THEN 1::real ELSE 0::real END FROM generate_series(1, 1536) AS i)),
    ('pitr-tenant', 'pitr-app', '{CHUNK_IDS[1]}', 'pitr-embedding',
     ARRAY(SELECT CASE WHEN i = 2 THEN 1::real ELSE 0::real END FROM generate_series(1, 1536) AS i)),
    ('pitr-tenant', 'pitr-app', '{CHUNK_IDS[2]}', 'pitr-embedding',
     ARRAY(SELECT CASE WHEN i = 3 THEN 1::real ELSE 0::real END FROM generate_series(1, 1536) AS i));
CREATE TABLE pitr_probe(
    marker text PRIMARY KEY,
    observed_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
INSERT INTO pitr_probe(marker) VALUES ('base_snapshot');
"""
        run(
            [
                "docker",
                "exec",
                "-i",
                primary,
                "psql",
                "-X",
                "-v",
                "ON_ERROR_STOP=1",
                "-U",
                "postgres",
                "-d",
                "ai_platform",
            ],
            input_bytes=fixture.encode(),
            label="load PITR fixture",
        )

        print("Taking pg_basebackup into a fresh restore volume ...")
        backup_started = time.monotonic()
        run(
            [
                "docker",
                "run",
                "--rm",
                "--network",
                network,
                "--user",
                "postgres",
                "-v",
                f"{restore_volume}:/var/lib/postgresql",
                "-e",
                "PGPASSWORD",
                "--entrypoint",
                "sh",
                args.image,
                "-c",
                "mkdir -p /var/lib/postgresql/18/docker && "
                "exec pg_basebackup -h primary -U postgres -D /var/lib/postgresql/18/docker "
                "-Fp -Xs --checkpoint=fast --no-password",
            ],
            label="pg_basebackup",
        )
        backup_seconds = time.monotonic() - backup_started
        _, backup_kib = volume_usage_kib(restore_volume, "/var/lib/postgresql")

        docker_exec(
            primary,
            "INSERT INTO pitr_probe(marker) VALUES ('after_base_before_target'); "
            "INSERT INTO platform_subject_access_decisions"
            "(tenant_id, application_id, subject_id, blocked, source, changed_by) "
            "VALUES ('pitr-tenant', 'pitr-app', 'pitr-reviewer', true, 'IDP', 'pitr-drill')",
        )
        target_time = docker_exec(
            primary,
            "SELECT to_char(clock_timestamp() AT TIME ZONE 'UTC', 'YYYY-MM-DD HH24:MI:SS.US') || '+00'",
        )
        time.sleep(2.0)
        archived_before = docker_exec(
            primary,
            "SELECT coalesce(last_archived_wal, '') || '|' || failed_count FROM pg_stat_archiver",
        )
        docker_exec(
            primary,
            "INSERT INTO pitr_probe(marker) VALUES ('after_target'); "
            "INSERT INTO platform_subject_access_decisions"
            "(tenant_id, application_id, subject_id, blocked, source, changed_by) "
            "VALUES ('pitr-tenant', 'pitr-app', 'pitr-reviewer', false, 'IDP', 'pitr-drill')",
        )
        docker_exec(primary, "SELECT pg_switch_wal()")
        deadline = time.monotonic() + 30
        archived_after = archived_before
        while time.monotonic() < deadline:
            archived_after = docker_exec(
                primary,
                "SELECT coalesce(last_archived_wal, '') || '|' || failed_count FROM pg_stat_archiver",
            )
            last_wal, failed_count = archived_after.split("|", 1)
            if failed_count != "0":
                raise CheckFailure("PostgreSQL reported failed WAL archiving")
            if last_wal and archived_after != archived_before:
                break
            time.sleep(0.25)
        else:
            raise CheckFailure("WAL archive did not advance after pg_switch_wal")
        archive_files, archive_kib = volume_usage_kib(archive_volume, "/archive")
        archived_wal = archived_after.split("|", 1)[0]

        archive_script = "/usr/local/bin/archive-wal.sh"
        temp_files = run(
            [
                "docker",
                "exec",
                primary,
                "sh",
                "-c",
                'find /archive -maxdepth 1 -name ".*.tmp.*" -print -quit',
            ],
            label="check WAL archive temporary files",
        ).stdout.decode().strip()
        if temp_files:
            raise CheckFailure(f"WAL archive left temporary files behind: {temp_files!r}")
        archived_mode = run(
            [
                "docker",
                "exec",
                primary,
                "stat",
                "-c",
                "%a",
                f"/archive/{archived_wal}",
            ],
            label="check archived WAL permissions",
        ).stdout.decode().strip()
        if archived_mode != "600":
            raise CheckFailure(f"Archived WAL mode is {archived_mode!r}, expected 600")

        before_retry = run(
            [
                "docker",
                "exec",
                primary,
                "sh",
                "-c",
                'stat -c "%i|%s" "/archive/$1"; sha256sum "/archive/$1" | awk \'{print $1}\'',
                "sh",
                archived_wal,
            ],
            label="inspect archived WAL",
        ).stdout.decode().strip()
        run(
            [
                "docker",
                "exec",
                primary,
                archive_script,
                f"/archive/{archived_wal}",
                archived_wal,
            ],
            label="idempotent WAL archive retry",
        )
        after_retry = run(
            [
                "docker",
                "exec",
                primary,
                "sh",
                "-c",
                'stat -c "%i|%s" "/archive/$1"; sha256sum "/archive/$1" | awk \'{print $1}\'',
                "sh",
                archived_wal,
            ],
            label="verify idempotent WAL archive retry",
        ).stdout.decode().strip()
        if after_retry != before_retry:
            raise CheckFailure("Idempotent WAL archive retry replaced the existing archived segment")

        conflict = run(
            [
                "docker",
                "exec",
                primary,
                "sh",
                "-c",
                'printf "conflicting-wal-content\\n" > /tmp/wal-conflict && '
                f'exec {archive_script} /tmp/wal-conflict "$1"',
                "sh",
                archived_wal,
            ],
            check=False,
        )
        conflict_output = (conflict.stdout + conflict.stderr).decode("utf-8", errors="replace")
        if conflict.returncode == 0 or "already exists with different content" not in conflict_output:
            raise CheckFailure(
                f"WAL archive did not reject an overwrite attempt: {conflict_output!r}"
            )
        after_conflict = run(
            [
                "docker",
                "exec",
                primary,
                "sh",
                "-c",
                'stat -c "%i|%s" "/archive/$1"; sha256sum "/archive/$1" | awk \'{print $1}\'',
                "sh",
                archived_wal,
            ],
            label="verify WAL archive after overwrite attempt",
        ).stdout.decode().strip()
        if after_conflict != before_retry:
            raise CheckFailure("Overwrite attempt modified the archived WAL")

        offsite_guard = run(
            [
                "docker",
                "exec",
                "-e",
                "WAL_ARCHIVE_REQUIRE_OFFSITE=true",
                "-e",
                "WAL_ARCHIVE_UPLOADER=",
                primary,
                archive_script,
                f"/archive/{archived_wal}",
                archived_wal,
            ],
            check=False,
        )
        guard_output = (offsite_guard.stdout + offsite_guard.stderr).decode(
            "utf-8", errors="replace"
        )
        if offsite_guard.returncode == 0 or "WAL_ARCHIVE_UPLOADER is required" not in guard_output:
            raise CheckFailure("WAL archive did not fail closed without the required offsite uploader")

        run(
            [
                "docker",
                "exec",
                "-i",
                primary,
                "sh",
                "-c",
                "cat > /tmp/wal-uploader-ok.sh && chmod 700 /tmp/wal-uploader-ok.sh",
            ],
            input_bytes=b"""#!/bin/sh
set -eu
source_file="$1"
wal_name="$2"
target="${3:?offsite target is required}"
mkdir -p /tmp/wal-offsite
cp "$source_file" "/tmp/wal-offsite/$wal_name"
cmp "$source_file" "/tmp/wal-offsite/$wal_name"
printf '%s|%s\\n' "$wal_name" "$target" > /tmp/wal-uploader.args
""",
            label="create WAL offsite uploader fixture",
        )
        run(
            [
                "docker",
                "exec",
                "-e",
                "WAL_ARCHIVE_REQUIRE_OFFSITE=true",
                "-e",
                "WAL_ARCHIVE_UPLOADER=/tmp/wal-uploader-ok.sh",
                "-e",
                "WAL_ARCHIVE_OFFSITE_TARGET=approved-target",
                primary,
                archive_script,
                f"/archive/{archived_wal}",
                archived_wal,
            ],
            label="WAL offsite handoff",
        )
        handoff = run(
            [
                "docker",
                "exec",
                primary,
                "sh",
                "-c",
                'cmp "/archive/$1" "/tmp/wal-offsite/$1" && cat /tmp/wal-uploader.args',
                "sh",
                archived_wal,
            ],
            label="verify WAL offsite handoff",
        ).stdout.decode().strip()
        if handoff != f"{archived_wal}|approved-target":
            raise CheckFailure(f"WAL offsite uploader received unexpected input: {handoff!r}")

        failed_handoff = run(
            [
                "docker",
                "exec",
                "-e",
                "WAL_ARCHIVE_REQUIRE_OFFSITE=true",
                "-e",
                "WAL_ARCHIVE_UPLOADER=/bin/false",
                primary,
                archive_script,
                f"/archive/{archived_wal}",
                archived_wal,
            ],
            check=False,
        )
        failed_handoff_output = (failed_handoff.stdout + failed_handoff.stderr).decode(
            "utf-8", errors="replace"
        )
        if (
            failed_handoff.returncode == 0
            or "offsite handoff failed" not in failed_handoff_output
        ):
            raise CheckFailure("WAL archive did not fail closed when the offsite uploader failed")
        preserved = run(
            [
                "docker",
                "exec",
                primary,
                "sh",
                "-c",
                'stat -c "%i|%s" "/archive/$1"; sha256sum "/archive/$1" | awk \'{print $1}\'',
                "sh",
                archived_wal,
            ],
            label="verify local WAL retention after offsite failure",
        ).stdout.decode().strip()
        if preserved != before_retry:
            raise CheckFailure("Failed WAL offsite handoff modified the retained local archive")

        print("Restoring base backup to the requested timestamp and promoting ...")
        run(
            [
                "docker",
                "run",
                "--rm",
                "--user",
                "postgres",
                "--entrypoint",
                "sh",
                "-v",
                f"{restore_volume}:/var/lib/postgresql",
                args.image,
                "-c",
                "touch /var/lib/postgresql/18/docker/recovery.signal",
            ],
            label="create recovery.signal",
        )
        recovery_started = time.monotonic()
        run(
            [
                "docker",
                "run",
                "-d",
                "--name",
                restore,
                "--network",
                network,
                "--network-alias",
                "restore",
                "-v",
                f"{restore_volume}:/var/lib/postgresql",
                "-v",
                f"{archive_volume}:/archive",
                "-e",
                "POSTGRES_PASSWORD",
                args.image,
                "-c",
                "archive_mode=off",
                "-c",
                "hot_standby=on",
                "-c",
                "restore_command=cp /archive/%f %p",
                "-c",
                f"recovery_target_time={target_time}",
                "-c",
                "recovery_target_action=promote",
            ],
            label="start restore",
        )
        deadline = time.monotonic() + 60
        while time.monotonic() < deadline:
            if not container_running(restore):
                raise CheckFailure("Restore container exited before promotion")
            state = run(
                [
                    "docker",
                    "exec",
                    restore,
                    "psql",
                    "-X",
                    "-U",
                    "postgres",
                    "-d",
                    "ai_platform",
                    "-At",
                    "-c",
                    "SELECT pg_is_in_recovery()",
                ],
                check=False,
            )
            if state.returncode == 0 and state.stdout.strip() == b"f":
                break
            time.sleep(0.4)
        else:
            raise CheckFailure("Restore did not promote within 60s")
        recovery_seconds = time.monotonic() - recovery_started

        markers = docker_exec(
            restore,
            "SELECT string_agg(marker, ',' ORDER BY marker) FROM pitr_probe",
        )
        if markers != "after_base_before_target,base_snapshot":
            raise CheckFailure(f"Unexpected PITR markers after restore: {markers!r}")
        source_markers = docker_exec(
            primary,
            "SELECT string_agg(marker, ',' ORDER BY marker) FROM pitr_probe",
        )
        if source_markers != "after_base_before_target,after_target,base_snapshot":
            raise CheckFailure(f"Source markers were unexpectedly changed: {source_markers!r}")

        decisions_sql = ("SELECT blocked FROM platform_subject_access_decisions "
                         "WHERE tenant_id = 'pitr-tenant' AND application_id = 'pitr-app' "
                         "AND subject_id = 'pitr-reviewer' ORDER BY decision_id")
        if docker_exec(restore, decisions_sql) != "t" or docker_exec(primary, decisions_sql) != "t\nf":
            raise CheckFailure("PITR did not preserve only the pre-target V15 revocation")
        event_sql = (
            "SELECT subject_id || '|' || CASE WHEN blocked THEN 't' ELSE 'f' END || '|' || source || '|' || "
            "event_id || '|' || source_sequence || '|' || event_fingerprint "
            "FROM platform_subject_access_decisions WHERE event_id IS NOT NULL ORDER BY event_id"
        )
        expected_event = "pitr-event-subject|t|IDP|pitr-event-1|42|" + "b" * 64
        if docker_exec(restore, event_sql) != expected_event or docker_exec(primary, event_sql) != expected_event:
            raise CheckFailure("PITR did not preserve V16 IDP event metadata")
        v16_objects = docker_exec(
            restore,
            "SELECT (SELECT count(*) FROM pg_indexes WHERE schemaname = 'public' "
            "AND tablename = 'platform_subject_access_decisions' "
            "AND indexname IN ('platform_subject_access_idp_event', 'platform_subject_access_effective')) || '|' || "
            "(SELECT count(*) FROM pg_constraint WHERE conname IN ('platform_subject_access_event_fields', "
            "'platform_subject_access_event_source', 'platform_subject_access_sequence_nonnegative'))",
        )
        if v16_objects != "2|3":
            raise CheckFailure(f"PITR did not preserve V16 event indexes or constraints: {v16_objects!r}")
        if docker_exec(restore, history_sql) != source_history:
            raise CheckFailure("PITR changed Flyway history")
        if docker_exec(restore, "SELECT count(*) FROM platform_runtime_worker_metrics(30)") != "3":
            raise CheckFailure("PITR did not preserve the V14 Worker aggregate")

        restored_vector_version = docker_exec(
            restore, "SELECT extversion FROM pg_extension WHERE extname = 'vector'"
        )
        if restored_vector_version != source_vector_version:
            raise CheckFailure(
                f"pgvector version changed: source {source_vector_version!r}, restore {restored_vector_version!r}"
            )
        index_definition = docker_exec(
            restore,
            "SELECT indexdef FROM pg_indexes WHERE schemaname = 'public' "
            "AND tablename = 'knowledge_chunk_embeddings' "
            "AND indexname = 'knowledge_chunk_embeddings_hnsw'",
        )
        if "USING hnsw" not in index_definition or "vector_cosine_ops" not in index_definition:
            raise CheckFailure(f"pgvector HNSW index was not restored: {index_definition!r}")
        counts = docker_exec(
            restore,
            "SELECT (SELECT count(*) FROM knowledge_chunks) || '|' || "
            "(SELECT count(*) FROM knowledge_chunk_embeddings) || '|' || "
            "(SELECT count(*) FROM knowledge_file_objects)",
        )
        if counts != "3|3|1":
            raise CheckFailure(f"Unexpected restored row counts: {counts!r}")
        file_check = docker_exec(
            restore,
            "SELECT encode(object_bytes, 'hex') || '|' || "
            "CASE WHEN object_sha256 = encode(sha256(object_bytes), 'hex') THEN 't' ELSE 'f' END "
            "FROM knowledge_file_objects",
        )
        if file_check != f"{FILE_HEX}|t":
            raise CheckFailure(f"Restored file bytes or checksum did not match: {file_check!r}")
        acl_check = docker_exec(
            restore,
            f"SELECT CASE WHEN knowledge_can_read('{DOCUMENT_IDS[2]}', 'pitr-reviewer') THEN 't' ELSE 'f' END || '|' || "
            f"CASE WHEN knowledge_can_read('{DOCUMENT_IDS[2]}', 'other-user') THEN 't' ELSE 'f' END",
        )
        if acl_check != "t|f":
            raise CheckFailure(f"Restored document ACL is incorrect: {acl_check!r}")

        vector_query = (
            "WITH probe AS ("
            "SELECT ARRAY(SELECT CASE WHEN i = 2 THEN 1::real ELSE 0::real END "
            "FROM generate_series(1, 1536) AS i)::public.vector(1536) AS value"
            ") SELECT e.chunk_id::text FROM knowledge_chunk_embeddings e "
            "ORDER BY e.embedding::public.vector(1536) OPERATOR(public.<=>) "
            "(SELECT value FROM probe) LIMIT 1"
        )
        nearest = docker_exec(restore, vector_query)
        if nearest != CHUNK_IDS[1]:
            raise CheckFailure(f"Restored pgvector nearest-neighbor result was {nearest!r}")
        plan = docker_exec(
            restore,
            "SET enable_seqscan = off; EXPLAIN (FORMAT TEXT) " + vector_query,
        )
        if "knowledge_chunk_embeddings_hnsw" not in plan:
            raise CheckFailure(f"pgvector query did not use the restored HNSW index:\n{plan}")

        print(f"PASS: base backup restored and promoted in {recovery_seconds:.2f}s.")
        print(f"PASS: V1-V{len(migrations)} history, V14 Worker aggregate, V15 pre-target revocation "
              "and V16 IDP event metadata, indexes and constraints survived.")
        print(
            f"PASS: WAL archive advanced to {archived_wal} "
            f"({archive_files} files, {archive_kib} KiB); base backup {backup_kib} KiB in {backup_seconds:.2f}s."
        )
        print(
            "PASS: archive-wal.sh committed atomically, retried idempotently, rejected overwrite "
            "and verified fail-closed offsite handoff."
        )
        print(
            f"PASS: recovery target {target_time} kept pre-target WAL state and excluded post-target writes."
        )
        print(f"PASS: vector extension {restored_vector_version}, HNSW index, nearest neighbor, file bytes/hash and ACL survived.")
        return 0
    except (CheckFailure, OSError) as error:
        print(f"FAIL: {redact(str(error))}", file=sys.stderr)
        diagnose()
        return 1
    finally:
        cleanup()


if __name__ == "__main__":
    sys.exit(main())
