#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
umask 077
if [[ -x /usr/libexec/java_home ]]; then
  export JAVA_HOME=$(/usr/libexec/java_home -v 25)
fi
export PATH="${JAVA_HOME:+$JAVA_HOME/bin:}/opt/homebrew/opt/postgresql@16/bin:$PATH"
mkdir -p target/w02
./mvnw -o -B -ntp -DskipTests package >target/w02/build.log 2>&1 || { tail -15 target/w02/build.log; exit 1; }
exec python3 -B dev/w02.py "$@"
