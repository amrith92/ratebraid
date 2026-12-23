#!/usr/bin/env bash
# Run with the directory produced by matrix.sh. Both selectors use the tuned build.
set -euo pipefail
kit=$(cd "$(dirname "$0")" && pwd)
out="$kit/out"
dest=$(realpath "$1")
cp="$dest/tuned/classes:$out/classes:$out/ab/out/lib/snakeyaml-2.2.jar"
java -XX:TieredStopAtLevel=1 -m jdk.compiler/com.sun.tools.javac.Main -cp "$cp" -d "$dest" "$kit/CheckFootprint.java"
cd "$out/ab"
for round in 1 2 3 4 5; do
    java -Xmx6g -javaagent:"$out/agent.jar" \
      --add-opens=java.base/java.util=ALL-UNNAMED --add-opens=java.base/java.lang=ALL-UNNAMED \
      --add-opens=java.base/java.util.concurrent=ALL-UNNAMED --add-opens=java.base/java.util.concurrent.atomic=ALL-UNNAMED \
      --add-opens=java.base/java.util.concurrent.locks=ALL-UNNAMED --add-opens=java.base/java.time=ALL-UNNAMED \
      -cp "$dest:$cp" bench.CheckFootprint "$round" | awk -v r="$round" 'NR>1 || r==1'
done
