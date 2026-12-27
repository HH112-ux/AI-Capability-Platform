#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
: "${DOCKER_HOST:?Select a dedicated Docker daemon}"
jars=(target/ai-capability-platform-*.jar)
[[ ${#jars[@]} == 1 && -f "${jars[0]}" ]]
tar -cf - dev/phase2/LinuxParserProbe.java "${jars[0]}" |
  docker run --rm --network none -i -w /work public.ecr.aws/docker/library/eclipse-temurin@sha256:a3004be8af9de358fb952d3535a3c3475d16d32430b9dff29f91a6fb8f9c8677 sh -ec '
    tar xf -
    jar xf target/*.jar
    cp="BOOT-INF/classes:BOOT-INF/lib/*"
    javac -proc:none -cp "$cp" -d . dev/phase2/LinuxParserProbe.java
    java -cp ".:$cp" io.github.hh112ux.platform.knowledge.ingest.LinuxParserProbe'
