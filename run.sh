#!/usr/bin/env bash
# Builds, tests and starts the demo. PORT=9000 ./run.sh takes another port.
set -euo pipefail
cd "$(dirname "$0")"
unset TORNADOVM_HOME # TornadoVM comes from Maven Central
app=target/quarkus-app/quarkus-run.jar
scripts/install-jitcast.sh
scripts/install-jitsql.sh
if [ ! -f $app ] || [ -n "$(find src pom.xml -newer $app)" ]; then
    ./mvnw -q -B package
fi
exec "${JAVA_HOME:+$JAVA_HOME/bin/}java" --add-modules jdk.incubator.vector --enable-native-access=ALL-UNNAMED -XX:MaxDirectMemorySize=8g ${JAVA_OPTS:-} -jar $app
