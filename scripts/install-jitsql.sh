#!/usr/bin/env bash
# Builds jitSQL at the commit that the demo was made with, into lib. Leaves ~/.m2's own jitSQL alone.
set -euo pipefail
cd "$(dirname "$0")/.."
commit=6f55c9f
[ -f "lib/ai/beestream/jitsql/jitsql-calcite/0.1.0-$commit/jitsql-calcite-0.1.0-$commit.jar" ] && exit 0
here=$PWD
source=$(mktemp -d)/jitSQL
git clone -q https://github.com/beestream-ai/jitSQL "$source"
git -C "$source" checkout -q $commit
find "$source" -name pom.xml -exec perl -pi -e "s/0\.1\.0-SNAPSHOT/0.1.0-$commit/" {} +
./mvnw -q -f "$source/pom.xml" deploy -pl jitsql-calcite -am -Dmaven.test.skip=true -DaltDeploymentRepository="lib::file://$here/lib"
