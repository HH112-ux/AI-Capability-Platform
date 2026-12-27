#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p target/k01
out="$PWD/target/k01"
tmp=$(mktemp -d "$out/replay.XXXXXX")
cleanup() {
    if [[ -f "$tmp/db/postmaster.pid" ]]; then
        pg_ctl -D "$tmp/db" -m fast -w stop >>"$out/pg.log"
    fi
    rm -rf "$tmp"
}
trap cleanup EXIT
port=$(python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1",0)); print(s.getsockname()[1])')
unset PGHOSTADDR PGSERVICE PGDATABASE PGOPTIONS
export PGPASSWORD
PGPASSWORD=$(python3 -c 'import secrets; print(secrets.token_hex(24))')
printf '%s\n' "$PGPASSWORD" >"$tmp/owner"
initdb -D "$tmp/db" -E UTF8 --locale=C -U ai_platform_owner -A scram-sha-256 --pwfile="$tmp/owner" >"$out/pg.log"
pg_ctl -D "$tmp/db" -o "-h 127.0.0.1 -k '' -p $port" -l "$out/pg.log" -w start
export PGHOST=127.0.0.1 PGPORT="$port" PGUSER=ai_platform_owner
testfile=src/test/java/io/github/hh112ux/platform/knowledge/answers/K01ReplayTest.java
base=7a8db80ece5fc8c6f94003e9ed00e1acd4bc7e13
roles=false
variants=(off after)
if [[ -e .git ]] && git cat-file -e "$base^{commit}" 2>/dev/null; then
    variants=(before off after)
else
    echo "Baseline unavailable. Running off and after only."
fi
for variant in "${variants[@]}"; do
    root=$PWD
    tests=K01ReplayTest,KnowledgeAnswerTest,EmbeddingClientTest
    baseline=false
    enabled=false
    if [[ "$variant" == before ]]; then
        baseline=true
        root=$tmp/base
        mkdir "$root"
        git archive "$base" | tar -x -C "$root"
        cp "$testfile" "$root/$testfile"
    else
        tests+=,K01EvidenceTest
        if [[ "$variant" == after ]]; then enabled=true; fi
    fi
    createdb ai_platform
    if [[ "$roles" == false ]]; then
        roles=true
        psql -X -v ON_ERROR_STOP=1 -d ai_platform -f src/test/resources/db/test-roles.sql >>"$out/pg.log"
    else
        psql -X -v ON_ERROR_STOP=1 -d ai_platform -c 'GRANT CREATE ON DATABASE ai_platform TO platform_migrator; GRANT USAGE, CREATE ON SCHEMA public TO platform_migrator' >>"$out/pg.log"
    fi
    (cd "$root" && ./mvnw -o -B -ntp -Dtest="$tests" \
        -Dk01.baseline="$baseline" -Dk01.port="$port" -Dplatform.knowledge.k01-enabled="$enabled" test) >"$out/$variant.log" 2>&1 || {
            tail -15 "$out/$variant.log"; exit 1;
        }
    cp "$root/target/k01.tsv" "$out/$variant.tsv"
    grep 'Tests run:' "$out/$variant.log" | tail -1
    dropdb ai_platform
done
if [[ ${variants[0]} == before ]]; then
    diff -u <(grep -v -- '-flight' "$out/before.tsv") <(grep -v -- '-flight' "$out/off.tsv")
fi
for variant in "${variants[@]}"; do
    awk -F '\t' 'NR==1 {for(i=13;i<=16;i++) name[i]=$i; next}
        {for(i=13;i<=16;i++) if($i!="-"){n[i]++; ok[i]+=($i=="true")}}
        END {for(i=13;i<=16;i++) printf "%s %d/%d ", name[i], ok[i], n[i]; print ""}' "$out/$variant.tsv" | sed "s/^/$variant /"
done
