#!/usr/bin/env python3
"""Verify encrypted scheduled backups, offsite handoff, retention and restore.

The script uses disposable Compose resources, an ephemeral OpenPGP key and
random database passwords. It never reads .env or real credentials.
"""

import hashlib
import os
import secrets
import stat
import subprocess
import sys
import tempfile
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
BACKUP_SCRIPT = ROOT / "ops" / "backup" / "backup.sh"
SAMPLE_BYTES_HEX = "ab" * 2048


class CheckFailure(RuntimeError):
    pass


def main() -> int:
    project = "backup-automation-" + secrets.token_hex(6)
    passwords = {
        "POSTGRES_PASSWORD": secrets.token_hex(24),
        "PLATFORM_DATABASE_RUNTIME_PASSWORD": secrets.token_hex(24),
        "PLATFORM_DATABASE_MIGRATOR_PASSWORD": secrets.token_hex(24),
    }
    base_env = {
        key: value
        for key, value in os.environ.items()
        if not key.startswith(("PLATFORM_", "COMPOSE_", "SPRING_", "POSTGRES_", "BACKUP_", "GNUPGHOME", "PG"))
    }
    base_env.update(passwords)

    def redact(value: str) -> str:
        for secret in passwords.values():
            value = value.replace(secret, "[redacted]")
        return value

    def run(argv: list[str], *, env: dict[str, str] | None = None, input_bytes: bytes | None = None,
            check: bool = True, cwd: Path = ROOT) -> subprocess.CompletedProcess:
        completed = subprocess.run(
            argv,
            cwd=cwd,
            env=env or base_env,
            input=input_bytes,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            check=False,
        )
        if check and completed.returncode != 0:
            detail = completed.stderr.decode("utf-8", errors="replace").strip()[-2500:]
            raise CheckFailure(f"{argv[0]} exited {completed.returncode}: {redact(detail)}")
        return completed

    def sha256(path: Path) -> str:
        return hashlib.sha256(path.read_bytes()).hexdigest()

    with tempfile.TemporaryDirectory(prefix="pba-") as folder:
        work = Path(folder)
        local_dir = work / "local"
        offsite_dir = work / "offsite"
        gnupg = work / "gnupg"
        for directory in (local_dir, offsite_dir, gnupg):
            directory.mkdir(mode=0o700)

        override = work / "compose.yaml"
        override.write_text("""
services:
  postgres:
    ports: !reset []
    volumes: !reset []
  postgres-restore:
    image: postgres:18.6
    init: true
    environment:
      POSTGRES_DB: ai_platform
      POSTGRES_USER: ai_platform_owner
      POSTGRES_PASSWORD: ${POSTGRES_PASSWORD}
    healthcheck:
      test: ["CMD-SHELL", "pg_isready -U ai_platform_owner -d ai_platform"]
      interval: 2s
      timeout: 2s
      retries: 30
""", encoding="utf-8")
        compose = [
            "docker", "compose", "--env-file", os.devnull, "-p", project,
            "-f", str(ROOT / "compose.yaml"), "-f", str(override),
        ]

        def cleanup() -> None:
            subprocess.run(
                compose + ["down", "--volumes", "--remove-orphans", "--timeout", "5"],
                cwd=ROOT, env=base_env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=False,
            )

        def start_service(service: str) -> None:
            started = run(compose + ["up", "-d", "--wait", service], check=False)
            if started.returncode != 0:
                logs = run(compose + ["logs", "--no-color", service], check=False)
                detail = (started.stderr + logs.stdout + logs.stderr).decode("utf-8", errors="replace")
                raise CheckFailure(f"Could not start {service}: {redact(detail)[-2500:]}")

        try:
            print("Generating ephemeral OpenPGP backup key ...")
            run(["gpg", "--batch", "--passphrase", "", "--quick-generate-key",
                 "Platform Backup Drill <backup-drill@example.invalid>", "rsa2048", "cert", "1d"],
                env={**base_env, "GNUPGHOME": str(gnupg)})
            listed = run(["gpg", "--batch", "--with-colons", "--list-secret-keys"],
                         env={**base_env, "GNUPGHOME": str(gnupg)}).stdout.decode()
            fingerprint = next(
                line.split(":")[9] for line in listed.splitlines()
                if line.startswith("fpr:") and len(line.split(":")) > 9
            )
            run(["gpg", "--batch", "--passphrase", "", "--quick-add-key", fingerprint,
                 "rsa2048", "encr", "1d"], env={**base_env, "GNUPGHOME": str(gnupg)})

            uploader = work / "uploader.sh"
            uploader.write_text("""#!/usr/bin/env bash
set -Eeuo pipefail
source_file="$1"
object_name="$2"
target="${3:?target directory is required}"
install -m 600 "$source_file" "$target/$object_name"
cmp "$source_file" "$target/$object_name"
""", encoding="utf-8")
            uploader.chmod(0o700)
            failing_uploader = work / "uploader-fail.sh"
            failing_uploader.write_text("""#!/usr/bin/env bash
printf 'simulated offsite outage for %s\n' "$2" >&2
exit 42
""", encoding="utf-8")
            failing_uploader.chmod(0o700)

            print("Starting isolated PostgreSQL 18.6 ...")
            start_service("postgres")
            psql_script = (
                'PGPASSWORD="$POSTGRES_PASSWORD" exec psql -X -v ON_ERROR_STOP=1 '
                '-U "$POSTGRES_USER" -d "$POSTGRES_DB" -At -c "$1"'
            )

            def source_sql(sql: str, *, stdin: bytes | None = None, check: bool = True) -> subprocess.CompletedProcess:
                if stdin is None:
                    return run(compose + ["exec", "-T", "postgres", "sh", "-c", psql_script, "psql", sql], check=check)
                script = (
                    'PGPASSWORD="$POSTGRES_PASSWORD" exec psql -X -v ON_ERROR_STOP=1 '
                    '-U "$POSTGRES_USER" -d "$POSTGRES_DB"'
                )
                return run(compose + ["exec", "-T", "postgres", "sh", "-c", script], input_bytes=stdin, check=check)

            source_sql(
                f"CREATE TABLE backup_probe(id integer PRIMARY KEY, payload text NOT NULL, raw bytea NOT NULL);"
                f"INSERT INTO backup_probe VALUES (1, 'encrypted-offsite-marker', decode('{SAMPLE_BYTES_HEX}', 'hex'));"
            )

            old_epoch = time.time() - 40 * 86400
            stale_paths = []
            for name in (
                "platform-20260101T000000Z-1.dump.gpg",
                "platform-20260101T000000Z-1.dump.gpg.sha256",
                "platform-20260101T000000Z-1.dump.gpg.meta",
            ):
                path = local_dir / name
                path.write_text("stale", encoding="utf-8")
                os.utime(path, (old_epoch, old_epoch))
                stale_paths.append(path)

            backup_env = {
                key: value for key, value in base_env.items()
                if not key.startswith(("PG", "BACKUP_", "GNUPGHOME"))
            }
            backup_env.update(passwords)
            backup_env.update({
                "BACKUP_SOURCE": "compose",
                "COMPOSE_PROJECT_NAME": project,
                "BACKUP_DIRECTORY": str(local_dir),
                "BACKUP_GPG_RECIPIENT": fingerprint,
                "BACKUP_RETENTION_DAYS": "35",
                "BACKUP_REQUIRE_OFFSITE": "true",
                "BACKUP_UPLOADER": str(uploader),
                "BACKUP_OFFSITE_TARGET": str(offsite_dir),
                "GNUPGHOME": str(gnupg),
            })

            print("Verifying fail-closed offsite configuration ...")
            fail_env = dict(backup_env)
            fail_env.pop("BACKUP_UPLOADER")
            failed = run([str(BACKUP_SCRIPT)], env=fail_env, check=False)
            if failed.returncode == 0 or b"BACKUP_UPLOADER is required" not in failed.stderr:
                raise CheckFailure("Backup script did not fail closed without an offsite uploader")

            print("Verifying an upload failure retains local encrypted objects and skips cleanup ...")
            failed_local_dir = work / "failed-local"
            failed_local_dir.mkdir(mode=0o700)
            failed_stale = failed_local_dir / "platform-20260101T000000Z-1.dump.gpg"
            failed_stale.write_text("stale", encoding="utf-8")
            os.utime(failed_stale, (old_epoch, old_epoch))
            failed_env = {
                **backup_env,
                "BACKUP_DIRECTORY": str(failed_local_dir),
                "BACKUP_UPLOADER": str(failing_uploader),
            }
            upload_failed = run([str(BACKUP_SCRIPT)], env=failed_env, check=False)
            if (
                upload_failed.returncode == 0
                or b"offsite handoff failed" not in upload_failed.stderr
            ):
                raise CheckFailure("Backup script did not fail closed when the offsite upload failed")
            if not failed_stale.exists():
                raise CheckFailure("Failed offsite handoff incorrectly ran local retention cleanup")
            failed_objects = list(failed_local_dir.glob("platform-*.dump.gpg"))
            if len(failed_objects) != 2 or list(failed_local_dir.glob("*.dump")):
                raise CheckFailure("Failed offsite handoff did not retain only the encrypted local objects")

            print("Running encrypted backup, retention and offsite handoff ...")
            completed = run([str(BACKUP_SCRIPT)], env=backup_env)
            output = completed.stdout.decode("utf-8", errors="replace")
            for secret in passwords.values():
                if secret in output or secret in completed.stderr.decode("utf-8", errors="replace"):
                    raise CheckFailure("Backup output exposed a database password")
            objects = list(local_dir.glob("platform-*.dump.gpg"))
            if len(objects) != 1:
                raise CheckFailure(f"Expected one encrypted backup object, found {len(objects)}")
            encrypted = objects[0]
            sidecar = Path(str(encrypted) + ".sha256")
            metadata = Path(str(encrypted) + ".meta")
            if not sidecar.is_file() or not metadata.is_file():
                raise CheckFailure("Backup checksum or metadata sidecar is missing")
            if stat.S_IMODE(encrypted.stat().st_mode) != 0o600:
                raise CheckFailure("Encrypted backup permissions are not 0600")
            if stat.S_IMODE(sidecar.stat().st_mode) != 0o600:
                raise CheckFailure("Backup checksum sidecar permissions are not 0600")
            if stat.S_IMODE(metadata.stat().st_mode) != 0o600:
                raise CheckFailure("Backup metadata sidecar permissions are not 0600")
            digest = sha256(encrypted)
            if sidecar.read_text(encoding="utf-8").split()[0] != digest:
                raise CheckFailure("Backup checksum sidecar does not match")
            meta = dict(line.split("=", 1) for line in metadata.read_text(encoding="utf-8").splitlines())
            if meta["sha256"] != digest or meta["encryption"] != "openpgp-aes256":
                raise CheckFailure("Backup metadata does not match encrypted object")
            if (offsite_dir / encrypted.name).read_bytes() != encrypted.read_bytes():
                raise CheckFailure("Offsite object differs from the local encrypted backup")
            if (offsite_dir / sidecar.name).read_bytes() != sidecar.read_bytes():
                raise CheckFailure("Offsite checksum sidecar differs from the local copy")
            if (offsite_dir / metadata.name).read_bytes() != metadata.read_bytes():
                raise CheckFailure("Offsite metadata sidecar differs from the local copy")
            if any(path.exists() for path in stale_paths):
                raise CheckFailure("Expired backup objects were not removed after successful upload")
            if list(local_dir.glob("*.dump")):
                raise CheckFailure("Plaintext custom archive remained in the backup directory")

            print("Decrypting and restoring into a fresh PostgreSQL instance ...")
            decrypted = work / "restored.dump"
            run(["gpg", "--batch", "--yes", "--output", str(decrypted), "--decrypt", str(encrypted)],
                env={**base_env, "GNUPGHOME": str(gnupg)})
            packet_result = run(["gpg", "--batch", "--list-packets", str(encrypted)],
                                env={**base_env, "LC_ALL": "C", "GNUPGHOME": str(gnupg)})
            listed = packet_result.stdout + packet_result.stderr
            if (
                encrypted.read_bytes()[:5] == b"PGDMP"
                or (b":pubkey enc packet:" not in listed.lower()
                    and b"encrypted data packet" not in listed.lower())
            ):
                raise CheckFailure(f"Backup is not an encrypted OpenPGP data packet: {listed[:160]!r}")
            start_service("postgres-restore")
            restore_script = (
                'PGPASSWORD="$POSTGRES_PASSWORD" exec pg_restore -U "$POSTGRES_USER" '
                '-d "$POSTGRES_DB" --exit-on-error --single-transaction'
            )
            run(compose + ["exec", "-T", "postgres-restore", "sh", "-c", restore_script],
                input_bytes=decrypted.read_bytes())

            check_script = (
                'PGPASSWORD="$POSTGRES_PASSWORD" exec psql -X -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" '
                '-d "$POSTGRES_DB" -At -F "|" -c "$1"'
            )
            restored = run(compose + ["exec", "-T", "postgres-restore", "sh", "-c", check_script,
                                      "psql", "SELECT id, payload, encode(raw, 'hex') FROM backup_probe"]).stdout.decode().strip()
            if restored != f"1|encrypted-offsite-marker|{SAMPLE_BYTES_HEX}":
                raise CheckFailure("Restored probe data does not match the encrypted source snapshot")
            if source_sql("SELECT count(*) FROM backup_probe", check=False).stdout.decode().strip() != "1":
                raise CheckFailure("Source database lost its probe row")

            print("PASS: encrypted backup was verified, offsite-transferred and restored.")
            print("PASS: expired retention objects were removed only after successful handoff.")
            print("PASS: no plaintext archive or database password was exposed.")
            return 0
        except (CheckFailure, subprocess.SubprocessError) as error:
            print(f"FAIL: {redact(str(error))}", file=sys.stderr)
            return 1
        finally:
            subprocess.run(
                ["gpgconf", "--homedir", str(gnupg), "--kill", "all"],
                env={**base_env, "GNUPGHOME": str(gnupg)},
                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, check=False,
            )
            cleanup()


if __name__ == "__main__":
    sys.exit(main())
