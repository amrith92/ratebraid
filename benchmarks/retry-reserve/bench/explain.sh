#!/usr/bin/env bash
set -eu
java -XX:ActiveProcessorCount=1 -XX:TieredStopAtLevel=1 -m jdk.compiler/com.sun.tools.javac.Main -cp "$W/bin:$W/classes:$CP" -d "$W/bin" bench/Explain.java
export WORK="$W" CORE_CP="$CP" OVERLAY="$W/paired"
for seed in 17 31 73;do
  for every in 0 1;do
    bash bench/java.sh -Dside=64 -Dsalt=$seed Explain "$every" > "${OUT:-raw}/explain-$seed-$every.csv"
  done
done
