#!/usr/bin/env bash
# Encrypted PostgreSQL custom-format backup with optional offsite handoff.
# This script never prints database passwords or key material.
set -Eeuo pipefail

fail() {
  printf 'backup: %s\n' "$*" >&2
  exit 1
}

require_value() {
  local name="$1"
  [[ -n "${!name:-}" ]] || fail "$name is required"
}

sha256_file() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | awk '{print $1}'
  elif command -v shasum >/dev/null 2>&1; then
    shasum -a 256 "$1" | awk '{print $1}'
  else
    fail "sha256sum or shasum is required"
  fi
}

require_value BACKUP_DIRECTORY
require_value BACKUP_GPG_RECIPIENT
[[ "$BACKUP_DIRECTORY" = /* ]] || fail "BACKUP_DIRECTORY must be an absolute path"
mkdir -p "$BACKUP_DIRECTORY"
chmod 700 "$BACKUP_DIRECTORY"

retention_days="${BACKUP_RETENTION_DAYS:-35}"
[[ "$retention_days" =~ ^[1-9][0-9]*$ ]] || fail "BACKUP_RETENTION_DAYS must be a positive integer"
source_mode="${BACKUP_SOURCE:-host}"
[[ "$source_mode" == "host" || "$source_mode" == "compose" ]] || fail "BACKUP_SOURCE must be host or compose"
require_offsite="${BACKUP_REQUIRE_OFFSITE:-true}"
[[ "$require_offsite" == "true" || "$require_offsite" == "false" ]] || fail "BACKUP_REQUIRE_OFFSITE must be true or false"
if [[ "$require_offsite" == "true" ]]; then
  require_value BACKUP_UPLOADER
fi
if [[ -n "${BACKUP_UPLOADER:-}" ]]; then
  [[ -x "$BACKUP_UPLOADER" ]] || fail "BACKUP_UPLOADER is not executable"
fi
command -v gpg >/dev/null 2>&1 || fail "gpg is required"

script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
repo_root="$(cd "$script_dir/../.." && pwd)"
umask 077

work_dir="$(mktemp -d "$BACKUP_DIRECTORY/.backup-work.XXXXXX")"
trap 'rm -rf -- "$work_dir"' EXIT

plain_archive="$work_dir/platform.dump"
encrypted_archive="$work_dir/platform.dump.gpg"

dump_args=(--format=custom --compress=6 --no-password)

if [[ "$source_mode" == "compose" ]]; then
  command -v docker >/dev/null 2>&1 || fail "docker is required for BACKUP_SOURCE=compose"
  compose=(docker compose --env-file /dev/null -f "$repo_root/compose.yaml" -p "${COMPOSE_PROJECT_NAME:-ai-capability-platform}")
  # shellcheck disable=SC2016 # Expanded by the container shell, not the backup host.
  dump_script='PGPASSWORD="$POSTGRES_PASSWORD" exec pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" --format=custom --compress=6 --no-password'
  "${compose[@]}" exec -T postgres sh -c "$dump_script" > "$plain_archive"
else
  command -v pg_dump >/dev/null 2>&1 || fail "pg_dump is required for BACKUP_SOURCE=host"
  command -v pg_restore >/dev/null 2>&1 || fail "pg_restore is required for BACKUP_SOURCE=host"
  for argument in "$@"; do
    case "$argument" in
      --format|--format=*|-F|-F*) fail "The custom archive format is fixed and cannot be overridden" ;;
    esac
  done
  pg_dump "${dump_args[@]}" "$@" > "$plain_archive"
fi

[[ -s "$plain_archive" ]] || fail "pg_dump produced an empty archive"

if [[ "$source_mode" == "compose" ]]; then
  "${compose[@]}" exec -T postgres sh -c 'exec pg_restore --list' < "$plain_archive" >/dev/null \
    || fail "pg_restore could not read the archive"
else
  pg_restore --list "$plain_archive" >/dev/null || fail "pg_restore could not read the archive"
fi

gpg --batch --yes --cipher-algo AES256 \
  --output "$encrypted_archive" --encrypt --recipient "$BACKUP_GPG_RECIPIENT" "$plain_archive"
[[ -s "$encrypted_archive" ]] || fail "GPG produced an empty encrypted archive"
gpg --batch --list-packets "$encrypted_archive" >/dev/null || fail "GPG could not validate the encrypted archive"
rm -f -- "$plain_archive"

created_utc="$(date -u +%Y%m%dT%H%M%SZ)"
object_name="platform-${created_utc}-$$.dump.gpg"
final_path="$BACKUP_DIRECTORY/$object_name"
checksum_path="$final_path.sha256"
metadata_path="$final_path.meta"
encrypted_checksum="$(sha256_file "$encrypted_archive")"

install -m 600 "$encrypted_archive" "$final_path"
[[ "$(sha256_file "$final_path")" == "$encrypted_checksum" ]] || fail "local copy checksum mismatch"
printf '%s  %s\n' "$encrypted_checksum" "$object_name" > "$checksum_path"
chmod 600 "$checksum_path"
cat > "$metadata_path" <<EOF
created_utc=$created_utc
object=$object_name
sha256=$encrypted_checksum
size_bytes=$(wc -c < "$final_path" | tr -d ' ')
format=postgresql-custom
encryption=openpgp-aes256
EOF
chmod 600 "$metadata_path"

if [[ -n "${BACKUP_UPLOADER:-}" ]]; then
  if ! "$BACKUP_UPLOADER" "$final_path" "$object_name" "${BACKUP_OFFSITE_TARGET:-}"; then
    fail "offsite handoff failed; local encrypted backup retained"
  fi
  if ! "$BACKUP_UPLOADER" "$checksum_path" "$object_name.sha256" "${BACKUP_OFFSITE_TARGET:-}"; then
    fail "offsite checksum handoff failed; local encrypted backup retained"
  fi
  if ! "$BACKUP_UPLOADER" "$metadata_path" "$object_name.meta" "${BACKUP_OFFSITE_TARGET:-}"; then
    fail "offsite metadata handoff failed; local encrypted backup retained"
  fi
fi

find "$BACKUP_DIRECTORY" -maxdepth 1 -type f \
  \( -name 'platform-*.dump.gpg' -o -name 'platform-*.dump.gpg.sha256' -o -name 'platform-*.dump.gpg.meta' \) \
  -mtime +"$retention_days" -delete

printf 'backup complete: object=%s size_bytes=%s sha256=%s\n' \
  "$object_name" "$(wc -c < "$final_path" | tr -d ' ')" "$encrypted_checksum"
