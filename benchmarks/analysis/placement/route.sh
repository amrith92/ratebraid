#!/usr/bin/env bash
# Use run.sh setup with a fresh WORK, then run.sh route.
set -euo pipefail
out=$(mktemp -d results/route.XXXXXX)
echo "Writing to $out"
cpus=${ROUTE_CPUS:-4-8}
cp='bench/classes:bench/lib/*'
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
profile="$PWD/profile"
source_root=$PWD
if [[ ${FULL_SCAN:-0} == 1 ]]; then
    # Earlier implementation differs only in reserve lookup and constructor validation.
    rev=4772435b6d623bc8f6de16d8686ccefe2003b7ce
    file=core/src/main/java/io/ratebraid/core/PackedLedger.java
    mkdir -p "$tmp/engine/$(dirname "$file")"
    git -C engine show "$rev:$file" >"$tmp/engine/$file"
    java -m jdk.compiler/com.sun.tools.javac.Main -source 17 -target 17 -proc:none \
        -cp "$cp" -d "$tmp/full" "$tmp/engine/$file"
    cp="$tmp/full:$cp"
    source_root=$tmp
fi
flags=(-ea -XX:-UsePerfData -XX:+UseSerialGC -Xmn64m)
for seed in 4 17; do
    taskset -c "$cpus" java "${flags[@]}" -Dseed="$seed" -Xms160m -Xmx4100m \
        -cp "$cp" RouteMatch >"$out/match-$seed.csv" 2>"$out/match-$seed.log"
    cat "$out/match-$seed.csv"
done
for layout in BLOCKED ROUTED; do
    taskset -c "${INGRESS_CPUS:-$cpus}" java "${flags[@]}" -DthreeIngress=scalar \
        -Xmx2800m -cp "$cp" Ingress "$layout" \
        >"$out/queue-$layout.csv" 2>"$out/queue-$layout.log"
done
sed s/Layout.FIXED/Layout.ROUTED/ bench/Footprint.java >"$tmp/Footprint.java"
java -m jdk.compiler/com.sun.tools.javac.Main -cp bench/classes -d "$tmp" "$tmp/Footprint.java"
for i in 1 2 3; do
    java "${flags[@]}" -Xms160m -Xmx2800m -XX:TLABSize=2048 -XX:-ResizeTLAB \
        -cp "$tmp:$cp" Footprint >"$out/footprint-$i.csv"
done
(cd "$source_root"; python3 "$profile/route_probe.py" "$tmp/probe")
java -m jdk.compiler/com.sun.tools.javac.Main -cp "$cp" -d "$tmp/probe" \
    "$tmp/probe/PackedLedger.java" profile/BlockProbe.java profile/RouteProbe.java
for mode in false true; do
    java -ea -XX:-UsePerfData -XX:+UseSerialGC -Xmx320m -Drouted="$mode" \
        -cp "$tmp/probe:$cp" io.ratebraid.core.RouteProbe >"$out/lines-$mode.csv"
done
python3 profile/check_route.py "$out"
