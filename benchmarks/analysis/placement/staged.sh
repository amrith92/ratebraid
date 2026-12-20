#!/usr/bin/env bash
set -euo pipefail
dest=results/staged
mkdir -p "$dest" staged-footprint
cp='bench/classes:bench/lib/*'
opts=(-ea -XX:-UsePerfData -XX:+UseSerialGC -Xmn64m)
owners=${OWNER_CPUS:-4-8}
sed 's/Layout.FIXED/Layout.WORDS/' bench/Footprint.java >staged-footprint/Footprint.java
java -m jdk.compiler/com.sun.tools.javac.Main -cp bench/classes -d staged-footprint staged-footprint/Footprint.java
for i in 1 2 3; do
    taskset -c "${MEMORY_CPUS:-2,3}" java "${opts[@]}" -Xms160m -Xmx2800m -XX:TLABSize=2048 -XX:-ResizeTLAB \
        -cp "staged-footprint:$cp" Footprint >"$dest/footprint-$i.csv"
done
sweep(){
    taskset -c "$owners" java "${opts[@]}" -Xmx2800m -cp "$cp" Stages >"$dest/$1.csv" 2>"$dest/$1.log"
}
sweep sweep
taskset -c "$owners" java "${opts[@]}" -Dseed=4 -Dwidth=8 -Xms160m -Xmx5400m -cp "$cp" StageMatch \
    >"$dest/match-4-8.csv" 2>"$dest/match-4-8.log"
for w in 0 8; do
    taskset -c "${INGRESS_CPUS:-0-8}" java "${opts[@]}" -DstagedWidth="$w" -Xmx2800m -cp "$cp" Ingress WORDS \
        >"$dest/ingress-$w.csv" 2>"$dest/ingress-$w.log"
done
sweep repeat
taskset -c "${INGRESS_CPUS:-0-8}" java "${opts[@]}" -DstagedWidth=0 -Xmx2800m -cp "$cp" Ingress WORDS \
    >"$dest/ingress-control.csv" 2>"$dest/ingress-control.log"
java -ea -cp "$cp" StageDepth >"$dest/depth.csv"
python3 profile/check_staged.py "$dest"
