#!/usr/bin/env bash
set -euo pipefail
kit=$(cd "$(dirname "$0")" && pwd)
out="$kit/out"
dest=$(realpath -m "$1")
mkdir "$dest"
cp="$out/classes:$out/ab/out/lib/bucket.jar:$out/ab/out/lib/caffeine-3.2.2.jar:$out/ab/out/lib/snakeyaml-2.2.jar"
for arm in baseline tuned; do
    dir=$dest/$arm
    mkdir -p "$dir/classes"
    cp -R "$out/$arm/src" "$dir/"
    sed -i 's/ThreadLocalRandom.current().nextLong()/io.ratebraid.core.TestSalts.next()/g' "$dir/src/io/ratebraid/core/"*.java
    java -XX:TieredStopAtLevel=1 -m jdk.compiler/com.sun.tools.javac.Main -cp "$cp" -d "$dir/classes" $(find "$dir/src" -name '*.java') "$kit"/{TestSalts,Run}.java
done
cd "$out/ab"
sha256sum -c twitter.sha256 >&2
for round in 1 2 3 4 5; do
    order=(baseline tuned)
    if ((round%2 == 0));then order=(tuned baseline);fi
    for i in 0 1; do
        arm=${order[$i]}
        echo "$arm $round"
        java -Xmx6g -javaagent:"$out/agent.jar" \
          --add-opens=java.base/java.util=ALL-UNNAMED --add-opens=java.base/java.lang=ALL-UNNAMED \
          --add-opens=java.base/java.util.concurrent=ALL-UNNAMED --add-opens=java.base/java.util.concurrent.atomic=ALL-UNNAMED \
          --add-opens=java.base/java.util.concurrent.locks=ALL-UNNAMED --add-opens=java.base/java.time=ALL-UNNAMED \
          -cp "$dest/$arm/classes:$cp" bench.Run "$round" "$((i+1))" > "$dest/$arm-$round.csv"
    done
done
