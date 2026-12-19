#!/usr/bin/env bash
set -euo pipefail
# Change only packed capacity on the original CPU probe, then run it in new JVMs.
mkdir -p headroom
sed 's/?106000:/?112000:/' Probe.java >headroom/Probe.java
grep -q '?112000:' headroom/Probe.java
java -XX:-UsePerfData -m jdk.compiler/com.sun.tools.javac.Main -source 17 -target 17 -proc:none -cp "classes:$(printf '%s:' lib/*.jar)" -d headroom headroom/Probe.java
echo method,seed,accepted_per_million,cpu_ns_attempt,allocated_bytes_attempt,samples,p50_ns,p99_ns,p999_ns >headroom.csv
for i in {1..7}; do
    java -ea -XX:+UseSerialGC -XX:-UsePerfData -Xms192m -Xmx300m -cp 'headroom:classes:lib/*' Probe packed "$i" >>headroom.csv
done
