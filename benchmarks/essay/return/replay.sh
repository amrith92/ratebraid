#!/usr/bin/env bash
set -eu
mkdir -p "$WORK/diagnostic" raw
python3 make.py "$1" "$2" "$WORK/src"
java -XX:TieredStopAtLevel=1 -m jdk.compiler/com.sun.tools.javac.Main -d "$WORK/diagnostic" -cp "$WORK/bin:$CORE_CP" "$WORK"/src/*.java Trace.java Replay.java
export OVERLAY="$WORK/diagnostic"
for seed in 17 31 73;do
  for opt in false true;do
    bash run.sh -DsaltSeed=$seed -Droll=$opt Replay 1000000 4 > "raw/r-$seed-$opt.csv"
  done
done
