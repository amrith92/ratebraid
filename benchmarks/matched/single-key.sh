#!/usr/bin/env bash
# Abbreviated diagnostic only. See COMPETITIVE.md for the five-fork design.
set -euo pipefail
cd "$(dirname "$0")"/../..
./gradlew :benchmarks:jmhJar
jars=(benchmarks/build/libs/*-jmh.jar)
[[ ${#jars[@]} == 1 && -f "${jars[0]}" ]]
mkdir -p benchmarks/matched/out
dest=$(mktemp -d benchmarks/matched/out/jmh-XXXXXXXX)
echo "Writing JMH output to $dest"
for t in 1 4; do
    for mode in sample thrpt; do
        unit=ns
        if [[ "$mode" == thrpt ]]; then unit=s; fi
        java -jar "${jars[0]}" '.*CompetitiveBenchmark.*' -t "$t" -bm "$mode" -tu "$unit" \
            -f 1 -wi 2 -i 3 -w 500ms -r 500ms -prof gc -foe true -rf json -rff "$dest/$mode-$t.json"
    done
done
python3 benchmarks/matched/jmh_summary.py "$dest" > "$dest/single-key.csv"
