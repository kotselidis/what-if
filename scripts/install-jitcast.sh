#!/usr/bin/env bash
# Builds jitCast at the commit that the demo was made with, into lib. Leaves ~/.m2's own jitCast alone.
set -euo pipefail
cd "$(dirname "$0")/.."
commit=1ea676e
to=lib/ai/beestream/jitcast/0.1.0-$commit
[ -f "$to/jitcast-0.1.0-$commit.jar" ] && exit 0
source=${1:-}
if [ -z "$source" ]; then
    source=$(mktemp -d)/jitCast
    git clone -q https://github.com/beestream-ai/jitCast "$source"
    git -C "$source" checkout -q $commit
fi
(cd "$source" && ./mvnw -q package -DskipTests)
mkdir -p "$to"
cp "$source/target/jitcast-0.1.0-jdk22plus.jar" "$to/jitcast-0.1.0-$commit.jar"
cat >"$to/jitcast-0.1.0-$commit.pom" <<POM
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>ai.beestream</groupId><artifactId>jitcast</artifactId><version>0.1.0-$commit</version>
</project>
POM
