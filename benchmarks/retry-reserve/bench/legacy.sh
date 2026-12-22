#!/usr/bin/env bash
# Q1's 256-bucket exact owner control. Give tag and placement salts
# the same PRNG sequence as the other two arms. Leave sketch salts random.
set -eu
export WORK="$W" CORE_CP="$CP" OVERLAY="$W/legacy"
mkdir -p "$OVERLAY"
sed -e 's/int slots=Tag.slots(n).*;/int slots=1135408;/' -e 's/Long.getLong("salt"),side,every/Long.getLong("salt"),128,every/' bench/Trial.java > "$W/Trial.java"
java -XX:ActiveProcessorCount=1 -XX:TieredStopAtLevel=1 -m jdk.compiler/com.sun.tools.javac.Main -cp "$W/bin:$CP" -d "$OVERLAY" bench/legacy/*.java "$W/Trial.java"
for salt in 17 31 73;do
  for step in 64 0 1;do
    name="${OUT:-raw}/1000000-$salt-$step-legacy"
    bash bench/java.sh -Dside=0 -Dsalt="$salt" -DsaltSeed="$salt" Trial 1000000 2 "$step" > "$name.csv" 2>"$name.log"
  done
done
