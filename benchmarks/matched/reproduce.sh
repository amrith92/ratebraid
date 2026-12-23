#!/usr/bin/env bash
# Public data only. Create new output directories so no earlier run gets replaced.
set -euo pipefail
cd "$(dirname "$0")"
bash run.sh prepare
dest=$(mktemp -d "$PWD/out/study-XXXXXXXX")
echo "Writing results to $dest"
bash run.sh conformance > "$dest/histories.csv"
cp="$PWD/out/classes:$PWD/out/lib/ratebraid-core-1.1.0.jar:$PWD/out/lib/bucket.jar:$PWD/out/lib/caffeine-3.2.2.jar:$PWD/out/lib/snakeyaml-2.2.jar"
java -m jdk.compiler/com.sun.tools.javac.Main -cp "$cp" -d out/classes \
    ../src/jmh/java/io/ratebraid/benchmarks/CompetitiveReplay.java
for n in 100000 1000000; do
    python3 ../competitive.py "$cp" "$dest/run-$n" "$n" "$n" 5
    sed 's/\r$//' "$dest/run-$n/traces.csv" > "$dest/two-$n.csv"
done
bash run.sh public "$dest/public"
awk 'NR==1 || FNR>1' "$dest/public"/{million,churn,returning,flash,hot-route,stock,cluster006,cluster001,cluster002,cluster003}.csv > "$dest/three.csv"
bash run.sh reserve > "$dest/reserve.csv"
bash run.sh paced "$dest/paced"
awk 'NR==1 {print "round," $0} FNR==1 {round++; next} {print round "," $0}' "$dest/paced"/round-*.csv > "$dest/paced.csv"
python3 check.py "$dest"
