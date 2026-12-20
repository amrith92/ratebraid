#!/usr/bin/env bash
# Diagnostic fork only. Use the same snapshot and operator in both arms.
set -euo pipefail
variant=${1:-early}
case "$variant" in early|retain) ;; *) exit 2 ;; esac
dir=profile/$variant
source_root=core/src/main/java/io/ratebraid/core
snapshot=${EARLY_REV:-d6bbf5e9bf1fdc1cb2e11464d2576820136085fb}
mkdir "$dir"
git -C engine archive "$snapshot" "$source_root" | tar xf - -C "$dir"
root="$dir/$source_root"
python3 "profile/$variant.py" "$dir" "$root"
python3 profile/pair.py "$dir" "$root" d6bbf5e
java -m jdk.compiler/com.sun.tools.javac.Main -cp bench/classes -d "$dir" "$dir"/*.java
taskset -c "${PAIR_CPUS:-0,1,6-8}" java -ea -XX:+UseSerialGC -XX:-UsePerfData \
    -Xms160m -Xmx3900m -Xmn64m -cp "$dir:bench/classes:bench/lib/*" Twins \
    >"$dir/paired.csv" 2>"$dir/paired.log"
