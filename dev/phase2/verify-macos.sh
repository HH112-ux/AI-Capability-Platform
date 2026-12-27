#!/usr/bin/env bash
# Run on an isolated macOS host with PostgreSQL tools and a dedicated Docker daemon.
set -euo pipefail
cd "$(dirname "$0")/../.."
: "${DOCKER_HOST:?Select a dedicated Docker daemon}"
docker info --format '{{.ServerVersion}}'
export JAVA_HOME="$(/usr/libexec/java_home -v 25)"
export PATH="$JAVA_HOME/bin:$PATH"
unset PGHOSTADDR PGSERVICE PGDATABASE PGOPTIONS PLATFORM_UPDATE_OPENAPI
scratch=$(mktemp -d /tmp/s2-verify.XXXXXXXX)
cleanup() {
    for name in k01 k02; do
        if [[ -f "$scratch/$name/postmaster.pid" ]]; then
            pg_ctl -D "$scratch/$name" -m fast -w stop || return 1
        fi
    done
    rm -rf "$scratch"
}
trap cleanup EXIT
swiftc dev/k02/vision.swift -o "$scratch/vision"
args=()
for name in k01 k02; do
    port=$(python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1",0)); print(s.getsockname()[1])')
    initdb -D "$scratch/$name" -U ai_platform_owner --auth-local=trust --auth-host=scram-sha-256 --locale=C -E UTF8 >/dev/null
    pg_ctl -D "$scratch/$name" -l "$scratch/$name.log" -o "-k $scratch -h 127.0.0.1 -p $port" -w start
    createdb -h "$scratch" -p "$port" -U ai_platform_owner ai_platform
    psql -X -v ON_ERROR_STOP=1 -h "$scratch" -p "$port" -U ai_platform_owner -d ai_platform -f src/test/resources/db/test-roles.sql
    args+=("-D$name.port=$port")
done
./mvnw -o -B -ntp clean verify "${args[@]}" -Dk02.vision="$scratch/vision" -Dplatform.knowledge.k01-enabled=true
