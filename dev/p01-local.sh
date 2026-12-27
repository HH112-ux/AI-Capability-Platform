#!/bin/sh
set -eu

root=$(CDPATH='' cd -- "$(dirname -- "$0")/.." && pwd)
jar="$root/target/ai-capability-platform-0.4.0-beta.1.jar"
if [ ! -f "$jar" ]; then
    echo "Build the beta JAR first with JDK 25: ./mvnw -o -B -ntp -DskipTests package" >&2
    exit 1
fi

api_port=${P01_API_PORT:-18081}
db_port=${P01_DB_PORT:-15481}
for port in "$api_port" "$db_port"; do
    case "$port" in
        ''|*[!0-9]*) echo "Use numeric local ports." >&2; exit 1 ;;
    esac
    if [ "$port" -lt 1024 ] || [ "$port" -gt 65535 ] || [ "$port" -eq 8080 ]; then
        echo "Use local ports between 1024 and 65535, excluding 8080." >&2
        exit 1
    fi
done
if [ "$api_port" -eq "$db_port" ]; then
    echo "Choose different ports for API and PostgreSQL." >&2
    exit 1
fi

umask 077
state=$(mktemp -d /tmp/platform-p01.XXXXXXXX)
app_pid=
db_started=
cleanup() {
    trap - EXIT
    trap '' INT TERM
    if [ -n "$app_pid" ]; then
        kill -TERM "$app_pid" 2>/dev/null || true
        wait "$app_pid" 2>/dev/null || true
    fi
    if [ -n "$db_started" ]; then
        pg_ctl -D "$state/db" -m fast -w stop || return 1
    fi
    rm -rf -- "$state"
}
trap cleanup EXIT
trap 'cleanup; exit 130' INT
trap 'cleanup; exit 143' TERM

echo "P01 state and logs: $state"
initdb -D "$state/db" -U p01_owner --auth-local=trust --auth-host=scram-sha-256 \
    --encoding=UTF8 --locale=C > "$state/initdb.log" 2>&1
pg_ctl -D "$state/db" -l "$state/postgres.log" -w start \
    -o "-h 127.0.0.1 -p $db_port -k $state"
db_started=true
env -i PATH="$PATH" createdb -h "$state" -p "$db_port" -U p01_owner ai_platform
runtime_password=$(openssl rand -hex 24)
migrator_password=$(openssl rand -hex 24)
env -i PATH="$PATH" PGHOST="$state" PGPORT="$db_port" POSTGRES_USER=p01_owner POSTGRES_DB=ai_platform \
    PLATFORM_DATABASE_RUNTIME_PASSWORD="$runtime_password" \
    PLATFORM_DATABASE_MIGRATOR_PASSWORD="$migrator_password" sh "$root/dev/init-database.sh"

java=java
if [ -n "${JAVA_HOME:-}" ]; then
    java="$JAVA_HOME/bin/java"
fi
db_url="jdbc:postgresql://127.0.0.1:$db_port/ai_platform"
cd "$state"
env -i PATH="$PATH" \
    SERVER_ADDRESS=127.0.0.1 PORT="$api_port" \
    SPRING_DATASOURCE_URL="$db_url" SPRING_DATASOURCE_USERNAME=platform_runtime \
    SPRING_DATASOURCE_PASSWORD="$runtime_password" \
    SPRING_FLYWAY_URL="$db_url" SPRING_FLYWAY_USER=platform_migrator \
    SPRING_FLYWAY_PASSWORD="$migrator_password" \
    PLATFORM_ENVIRONMENT=development PLATFORM_SECURITY_MODE=development \
    PLATFORM_MODEL_MODE=stub PLATFORM_KNOWLEDGE_EMBEDDING_MODE=disabled \
    PLATFORM_RUNTIME_WORKER_ENABLED=true \
    "$java" -jar "$jar" --spring.config.location=classpath:/application.yml \
    > "$state/api.log" 2>&1 &
app_pid=$!
echo "P01 API: http://127.0.0.1:$api_port (wait for /actuator/health)"
wait "$app_pid"
