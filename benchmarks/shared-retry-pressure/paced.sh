#!/usr/bin/env bash
# Fresh, unmodified placement salts and a separate JVM per round and arm.
set -euo pipefail
kit=$(cd "$(dirname "$0")" && pwd)
out="$kit/out"
dest=$(realpath -m "$1")
mkdir "$dest"
cd "$out/ab"
cp="$out/classes:$PWD/out/lib/snakeyaml-2.2.jar"
for round in 1 2 3 4 5; do
    order=(baseline tuned)
    if ((round%2 == 0));then order=(tuned baseline);fi
    for arm in "${order[@]}"; do
        java -Xmx2g -javaagent:"$out/agent.jar" \
          --add-opens=java.base/java.util=ALL-UNNAMED --add-opens=java.base/java.lang=ALL-UNNAMED \
          --add-opens=java.base/java.util.concurrent=ALL-UNNAMED --add-opens=java.base/java.util.concurrent.atomic=ALL-UNNAMED \
          --add-opens=java.base/java.util.concurrent.locks=ALL-UNNAMED --add-opens=java.base/java.time=ALL-UNNAMED \
          -cp "$out/$arm/classes:$cp" bench.Replay paced churn,returning,flash,hot-route,stock ratebraid-combined \
          > "$dest/$arm-$round.csv"
    done
done
