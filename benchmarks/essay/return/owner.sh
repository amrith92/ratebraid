#!/usr/bin/env bash
set -eu
export OVERLAY="$WORK/owner"
mkdir -p "$OVERLAY"
python3 make.py "$1" "$2" "$WORK/kept"
python3 reserve.py "$WORK/kept"
python3 owner.py "$WORK/kept"
sed -e 's/public class Replay/public class Plain/' -e 's/if(live\[i\]) {/if(false) {/' -e 's/else if((i \& 63) == 0)/else if(false)/' "$WORK/kept/Replay.java" > "$WORK/kept/Plain.java"
java -XX:TieredStopAtLevel=1 -m jdk.compiler/com.sun.tools.javac.Main -d "$OVERLAY" -cp "$WORK/bin:$CORE_CP" "$WORK"/kept/*.java
for seed in 17 31 73;do
    bash run.sh -DsaltSeed=$seed Replay 1000000 4 > "raw/r-$seed-owner.csv"
    bash run.sh -DsaltSeed=$seed Plain 1000000 4 > "raw/plain-$seed-owner.csv"
done
