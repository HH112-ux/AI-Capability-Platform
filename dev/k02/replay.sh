#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
if [[ "$(uname -s)" != Darwin ]]; then
    echo "Vision requires macOS. Running default parser tests only." >&2
    exec ./mvnw -o -B -ntp -Dtest=ScanParserTest,KnowledgeFileParserTest,IsolatedFileParserTest test
fi
export JAVA_HOME="$(/usr/libexec/java_home -v 25)"
export PATH="$JAVA_HOME/bin:$PATH"
mkdir -p target/k02
swiftc dev/k02/vision.swift -o target/k02/vision
scratch=$(mktemp -d /tmp/k02.XXXXXXXX)
cleanup() {
    if [ -e "$scratch/db/postmaster.pid" ]; then
        pg_ctl -D "$scratch/db" -m fast -w stop || return 1
    fi
    rm -rf "$scratch"
}
trap cleanup EXIT
port=$(python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1",0)); print(s.getsockname()[1])')
initdb -D "$scratch/db" -U ai_platform_owner --auth-local=trust --auth-host=scram-sha-256 --locale=C -E UTF8
pg_ctl -D "$scratch/db" -l "$scratch/postgres.log" -o "-k $scratch -h 127.0.0.1 -p $port" -w start
createdb -h "$scratch" -p "$port" -U ai_platform_owner ai_platform
psql -X -v ON_ERROR_STOP=1 -h "$scratch" -p "$port" -U ai_platform_owner -d ai_platform -f src/test/resources/db/test-roles.sql
echo "K02 isolated PostgreSQL on 127.0.0.1:$port"
./mvnw -o -B -ntp -Dk02.port="$port" -Dk02.vision="$PWD/target/k02/vision" \
  -Dtest=ScanParserTest,ScanUploadIntegrationTest,KnowledgeFileParserTest,IsolatedFileParserTest,DocumentParserContractTest,KnowledgeFileScannerTest,IngestionLoggingTest test
