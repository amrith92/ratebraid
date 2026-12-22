#!/usr/bin/env bash
set -eu
mkdir -p "$WORK/reserve" raw
python3 make.py "$1" "$2" "$WORK/side"
python3 reserve.py "$WORK/side"
java -XX:TieredStopAtLevel=1 -m jdk.compiler/com.sun.tools.javac.Main -d "$WORK/reserve" -cp "$WORK/bin:$CORE_CP" "$WORK"/side/*.java
export OVERLAY="$WORK/reserve"
for seed in 17 31 73;do
    bash run.sh -DsaltSeed=$seed Replay 1000000 4 > "raw/r-$seed-reserve.csv"
done
