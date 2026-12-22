#!/usr/bin/env bash
# Fail-closed PostgreSQL WAL archive command with optional offsite handoff.
# PostgreSQL invokes this script as: archive-wal.sh %p %f
set -Eeuo pipefail

fail() {
  printf 'wal-archive: %s\n' "$*" >&2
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

[[ "$#" -eq 2 ]] || fail "usage: archive-wal.sh SOURCE_FILE WAL_NAME"
source_file="$1"
wal_name="$2"

# PostgreSQL archives WAL segments, timeline history files and backup-history
# label files through the same command.
[[ "$wal_name" =~ ^([0-9A-F]{24}|[0-9A-F]{8}\.history|[0-9A-F]{24}\.[0-9A-F]{8}\.backup)$ ]] \
  || fail "invalid WAL archive file name"
[[ -f "$source_file" && -r "$source_file" && -s "$source_file" && ! -L "$source_file" ]] \
  || fail "source WAL is missing, empty, unreadable or a symbolic link"

require_value WAL_ARCHIVE_DIRECTORY
[[ "$WAL_ARCHIVE_DIRECTORY" = /* ]] || fail "WAL_ARCHIVE_DIRECTORY must be an absolute path"
require_offsite="${WAL_ARCHIVE_REQUIRE_OFFSITE:-true}"
[[ "$require_offsite" == "true" || "$require_offsite" == "false" ]] \
  || fail "WAL_ARCHIVE_REQUIRE_OFFSITE must be true or false"
uploader="${WAL_ARCHIVE_UPLOADER:-}"
if [[ "$require_offsite" == "true" ]]; then
  require_value WAL_ARCHIVE_UPLOADER
fi
if [[ -n "$uploader" ]]; then
  [[ "$uploader" = /* && -x "$uploader" ]] \
    || fail "WAL_ARCHIVE_UPLOADER must be an executable absolute path"
fi

umask 077
mkdir -p "$WAL_ARCHIVE_DIRECTORY"
chmod 700 "$WAL_ARCHIVE_DIRECTORY"

destination="$WAL_ARCHIVE_DIRECTORY/$wal_name"
work_file="$(mktemp "$WAL_ARCHIVE_DIRECTORY/.${wal_name}.tmp.XXXXXX")"
trap 'rm -f -- "$work_file"' EXIT

source_checksum="$(sha256_file "$source_file")"
cp -- "$source_file" "$work_file"
# Keep owner-write so common restore_command `cp` produces a writable recovery segment.
chmod 0600 "$work_file"
sync
[[ "$(sha256_file "$work_file")" == "$source_checksum" ]] \
  || fail "source WAL changed while copying"

commit_local() {
  if [[ -e "$destination" || -L "$destination" ]]; then
    [[ -f "$destination" && ! -L "$destination" ]] \
      || fail "archive destination is not a regular file"
    [[ "$(sha256_file "$destination")" == "$source_checksum" ]] \
      || fail "archived WAL already exists with different content"
    return
  fi

  if ln -- "$work_file" "$destination" 2>/dev/null; then
    sync
    return
  fi

  [[ -f "$destination" && ! -L "$destination" ]] \
    || fail "could not commit WAL atomically"
  [[ "$(sha256_file "$destination")" == "$source_checksum" ]] \
    || fail "archived WAL already exists with different content"
}

commit_local
rm -f -- "$work_file"

if [[ -n "$uploader" ]]; then
  if ! "$uploader" "$destination" "$wal_name" "${WAL_ARCHIVE_OFFSITE_TARGET:-}"; then
    fail "offsite handoff failed for $wal_name; local archive retained for retry"
  fi
fi

printf 'wal archived: name=%s sha256=%s\n' "$wal_name" "$source_checksum"
