#!/bin/sh
# Only main classes and runtime dependencies. No test runner, database or application startup.
set -eu
cd "$(dirname "$0")/.."
if [ -n "${JAVA_HOME:-}" ]; then
    export PATH="$JAVA_HOME/bin:$PATH"
fi
./mvnw -o -q -B -ntp compile org.apache.maven.plugins:maven-dependency-plugin:3.10.0:build-classpath \
    -DincludeScope=runtime -Dmdep.outputFile=target/k03-runtime.cp
classpath="target/classes:$(cat target/k03-runtime.cp)"
mkdir -p target/k03-cli
javac -proc:none --release 21 -cp "$classpath" -d target/k03-cli \
    src/test/java/io/github/hh112ux/platform/inference/K03Replay.java
java -cp "target/k03-cli:$classpath" io.github.hh112ux.platform.inference.K03Replay "$@"
echo "K03 · target/k03-offline.json · 刷新 /admin/k03 查看本次决策"
