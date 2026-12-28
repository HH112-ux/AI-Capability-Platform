#!/bin/bash
# Run from the project root after packaging the JAR. Only uses loopback.
set -euo pipefail
cd "$(dirname "$0")/.."
umask 077
mkdir -p target/w02 target/w03
if [[ -x /usr/libexec/java_home ]]; then
  export JAVA_HOME=$(/usr/libexec/java_home -v 25)
fi
export PATH="${JAVA_HOME:+$JAVA_HOME/bin:}/opt/homebrew/opt/postgresql@16/bin:$PATH"
export W02_PORT="${W02_PORT:-18383}"
port="${W03_UI_PORT:-18384}"
log=$(mktemp -d target/w03/browser.XXXXXX)
# Keep the real fan-out checkpoint visible across several 200 ms UI polls.
W03_CANVAS_SMOKE=1 python3 -B dev/w02.py >"$log/api.log" 2>&1 &
api=$!
cleanup() {
  if [[ -n "${ui:-}" ]]; then kill "$ui" 2>/dev/null || true; wait "$ui" || true; fi
  kill "$api" 2>/dev/null || true
  wait "$api" || true
}
trap cleanup EXIT
ready() {
  for _ in {1..160}; do
    if grep -q 'http://127.0.0.1:' "$1"; then return; fi
    kill -0 "$2" 2>/dev/null || break
    sleep .25
  done
  echo "Local fixture failed, see $1" >&2
  exit 1
}
ready "$log/api.log" "$api"
python3 -B dev/f01.py --port "$port" --w01-api-port "$W02_PORT" --w01-identities target/w02/identities.json >"$log/ui.log" 2>&1 &
ui=$!
ready "$log/ui.log" "$ui"
node dev/f01/w03-smoke.cjs "$port"
node dev/f01/w01-smoke.cjs "$port" target/w02/identities.json "$W02_PORT"
