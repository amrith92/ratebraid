#!/usr/bin/env bash
set -eu
java -XX:ActiveProcessorCount=1 -XX:TieredStopAtLevel=1 -m jdk.compiler/com.sun.tools.javac.Main -cp "$W/bin:$W/classes:$CP" -d "$W/bin" bench/Bursts.java
export WORK="$W" CORE_CP="$CP"
for arm in ref paired;do
  side=0
  if [[ $arm = paired ]];then side=64;fi
  OVERLAY="$W/$arm" bash bench/java.sh -Dside=$side -Dsalt=89 Bursts >"${OUT:-raw}/bursts-$arm.csv" 2>"${OUT:-raw}/bursts-$arm.log"
done
