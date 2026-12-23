#!/usr/bin/env bash
# Diagnostic layout for the study VM only. Run on Linux with CPUs 0..8 available.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
out="$here/../out"
matrix=$(realpath "$1")
dest=$(realpath -m "$2")
mkdir "$dest"
cp="$dest:$out/classes:$out/ab/out/lib/snakeyaml-2.2.jar"
java -XX:TieredStopAtLevel=1 -m jdk.compiler/com.sun.tools.javac.Main -d "$dest" \
    -cp "$matrix/tuned/classes:$cp" "$here/Controlled.java"
for pair in '2 before' '2 after' '2 clock' '8 after' '8 before' '8 clock'; do
    read -r cpu arm <<< "$pair"
    build=tuned
    if [[ $arm == before ]];then build=baseline;fi
    dir="$dest/$arm-$cpu"
    python3 "$here/watch.py" "$cpu" "$dir" taskset -c 0,1,3,5,6,7 java -Xmx2g \
        -cp "$matrix/$build/classes:$cp" bench.Controlled "$dir" "$arm" 5 "$cpu" "${3:-churn}"
done
python3 "$here/host_report.py" "$dest" > "$dest/host.csv"
