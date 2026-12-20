#!/usr/bin/env bash
# From run.sh after setup. Only the untimed trace loads an instrumented class.
set -euo pipefail
out=$(mktemp -d results/block.XXXXXX)
echo "Writing to $out"
cpus=${BLOCK_CPUS:-4-8}
cp='bench/classes:bench/lib/*'
for seed in ${BLOCK_SEEDS:-4 17}; do
    taskset -c "$cpus" java -ea -Dseed="$seed" -XX:-UsePerfData -XX:+UseSerialGC \
        -Xms160m -Xmx4100m -Xmn64m -cp "$cp" BlockMatch \
        >"$out/match-$seed.csv" 2>"$out/match-$seed.log"
    cat "$out/match-$seed.csv"
done
taskset -c "$cpus" java -ea -XX:-UsePerfData -XX:+UseSerialGC -Xms160m -Xmx2800m \
    -Xmn64m -cp "$cp" BlockWindows >"$out/windows.csv"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
sed s/Layout.FIXED/Layout.BLOCKED/ bench/Footprint.java >"$tmp/Footprint.java"
java -m jdk.compiler/com.sun.tools.javac.Main -cp bench/classes -d "$tmp" "$tmp/Footprint.java"
for trial in 1 2 3; do
    java -ea -XX:+UseSerialGC -XX:-UsePerfData -Xms160m -Xmx2800m -Xmn64m \
        -XX:TLABSize=2048 -XX:-ResizeTLAB -cp "$tmp:$cp" Footprint >"$out/footprint-$trial.csv"
done
python3 profile/block_probe.py "$tmp/probe"
java -m jdk.compiler/com.sun.tools.javac.Main -cp "$cp" -d "$tmp/probe" \
    "$tmp/probe/PackedLedger.java" profile/BlockProbe.java
taskset -c "$cpus" java -ea -XX:-UsePerfData -XX:+UseSerialGC -Xmx400m \
    -cp "$tmp/probe:$cp" io.ratebraid.core.BlockProbe >"$out/lines.csv"
python3 profile/check_block.py "$out"
