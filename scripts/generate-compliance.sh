#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
MODE="${1:-write}"
if [[ "$MODE" != "write" && "$MODE" != "--check" ]]; then
  echo "usage: $0 [--check]" >&2
  exit 2
fi

mkdir -p "$ROOT/target"
WORK_DIR="$(mktemp -d "$ROOT/target/compliance.XXXXXX")"
cleanup() {
  rm -rf "$WORK_DIR"
}
trap cleanup EXIT

existing_sbom="$ROOT/docs/compliance/sbom.cdx.json"
epoch="${SOURCE_DATE_EPOCH:-}"
if [[ -z "$epoch" && "$MODE" == "--check" ]]; then
  if [[ ! -f "$existing_sbom" ]]; then
    echo "missing $existing_sbom; run $0 first" >&2
    exit 1
  fi
  epoch="$(
    python3 - "$existing_sbom" <<'PY'
import json
import sys
from datetime import datetime, timezone

timestamp = json.load(open(sys.argv[1], encoding="utf-8"))["metadata"]["timestamp"]
parsed = datetime.strptime(timestamp, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=timezone.utc)
print(int(parsed.timestamp()))
PY
  )"
elif [[ -z "$epoch" ]]; then
  epoch="$(git -C "$ROOT" log -1 --format=%ct -- pom.xml 2>/dev/null || true)"
  if [[ -z "$epoch" && -f "$existing_sbom" ]]; then
    epoch="$(
      python3 - "$existing_sbom" <<'PY'
import json
import sys
from datetime import datetime, timezone

timestamp = json.load(open(sys.argv[1], encoding="utf-8"))["metadata"]["timestamp"]
parsed = datetime.strptime(timestamp, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=timezone.utc)
print(int(parsed.timestamp()))
PY
    )"
  fi
fi
if [[ ! "$epoch" =~ ^[0-9]+$ ]]; then
  echo "SOURCE_DATE_EPOCH must be Unix seconds, or run in a Git checkout with pom.xml history" >&2
  exit 1
fi
timestamp="$(
  python3 - "$epoch" <<'PY'
from datetime import datetime, timezone
import sys

print(datetime.fromtimestamp(int(sys.argv[1]), tz=timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"))
PY
)"

if [[ "$MODE" == "--check" ]]; then
  OUT_DIR="$WORK_DIR/out"
  NOTICES_OUT="$WORK_DIR/THIRD_PARTY_NOTICES.md"
else
  OUT_DIR="$ROOT/docs/compliance"
  NOTICES_OUT="$ROOT/THIRD_PARTY_NOTICES.md"
fi

cd "$ROOT"
"$ROOT/mvnw" -B -ntp \
  org.cyclonedx:cyclonedx-maven-plugin:2.9.3:makeAggregateBom \
  -DoutputFormat=json \
  -DoutputName=sbom.raw \
  -DoutputDirectory="$WORK_DIR" \
  -DschemaVersion=1.6 \
  -DincludeCompileScope=true \
  -DincludeRuntimeScope=true \
  -DincludeProvidedScope=false \
  -DincludeSystemScope=false \
  -DincludeTestScope=true \
  -DincludeLicenseText=false \
  -DincludeBomSerialNumber=false \
  -Dcyclonedx.skipAttach=true

"$ROOT/mvnw" -B -ntp \
  org.apache.maven.plugins:maven-dependency-plugin:3.11.0:tree \
  -DoutputType=json \
  -DoutputFile="$WORK_DIR/dependency-tree.json"

python3 "$ROOT/scripts/compliance/build_inventory.py" \
  --raw-sbom "$WORK_DIR/sbom.raw.json" \
  --dependency-tree "$WORK_DIR/dependency-tree.json" \
  --timestamp "$timestamp" \
  --output-dir "$OUT_DIR" \
  --notices "$NOTICES_OUT"

python3 "$ROOT/scripts/compliance/check_compliance.py" \
  --sbom "$OUT_DIR/sbom.cdx.json" \
  --inventory "$OUT_DIR/dependency-licenses.json" \
  --notices "$NOTICES_OUT"

if [[ "$MODE" == "--check" ]]; then
  mismatch=0
  for relative in sbom.cdx.json dependency-licenses.json; do
    committed="$ROOT/docs/compliance/$relative"
    generated="$OUT_DIR/$relative"
    if ! cmp -s "$committed" "$generated"; then
      echo "compliance artifact differs from committed copy: docs/compliance/$relative" >&2
      diff -u "$committed" "$generated" | head -n 120 || true
      mismatch=1
    fi
  done
  if ! cmp -s "$ROOT/THIRD_PARTY_NOTICES.md" "$NOTICES_OUT"; then
    echo "compliance artifact differs from committed copy: THIRD_PARTY_NOTICES.md" >&2
    diff -u "$ROOT/THIRD_PARTY_NOTICES.md" "$NOTICES_OUT" | head -n 120 || true
    mismatch=1
  fi
  if [[ "$mismatch" -ne 0 ]]; then
    echo "run ./scripts/generate-compliance.sh and review the generated changes" >&2
    exit 1
  fi
  echo "Compliance artifacts are reproducible and match the existing generated files."
else
  echo "Updated docs/compliance/sbom.cdx.json, docs/compliance/dependency-licenses.json and THIRD_PARTY_NOTICES.md."
fi
