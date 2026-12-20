#!/usr/bin/env bash
# Use the normal placement setup first. Each matched arm uses an independent WORDS ledger.
set -euo pipefail
dest=results/three
mkdir -p "$dest" three-footprint
cp='bench/classes:bench/lib/*'
flags=(-ea -XX:-UsePerfData -XX:+UseSerialGC -Xmn64m)
owners=${OWNER_CPUS:-4-8}
sed 's/Layout.FIXED/Layout.WORDS/' bench/Footprint.java >three-footprint/Footprint.java
java -m jdk.compiler/com.sun.tools.javac.Main -cp bench/classes -d three-footprint three-footprint/Footprint.java
for i in 1 2 3; do
    taskset -c "${MEMORY_CPUS:-2,3}" java "${flags[@]}" -Xms160m -Xmx2800m -XX:TLABSize=2048 -XX:-ResizeTLAB \
        -cp "three-footprint:$cp" Footprint >"$dest/footprint-$i.csv"
done
matched(){
    local seed=$1
    taskset -c "$owners" java "${flags[@]}" -Dseed="$seed" -Xms160m -Xmx4100m -cp "$cp" ThreeMatch \
        >"$dest/match-$seed.csv" 2>"$dest/match-$seed.log"
    java -ea -DdepthWidth=3 -DdepthSeed="$seed" -cp "$cp" StageDepth >"$dest/depth-$seed.csv"
}
matched 4
taskset -c "$owners" java "${flags[@]}" -Dseed=17 -Xmx2800m -cp "$cp" ThreeCycle \
    >"$dest/cycle-17.csv" 2>"$dest/cycle-17.log"
for mode in scalar three; do
    taskset -c "${INGRESS_CPUS:-0-8}" java "${flags[@]}" -DthreeIngress="$mode" -Xmx2800m -cp "$cp" Ingress WORDS \
        >"$dest/queue-$mode.csv" 2>"$dest/queue-$mode.log"
done
matched 17
python3 profile/check_three.py "$dest"
