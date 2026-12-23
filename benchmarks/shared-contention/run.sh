#!/usr/bin/env bash
# From a separate Admission Bench checkout at 5296537f6a41d61f8fe01a21942e348671736c72.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
new=$(realpath "$here/../..")
out=$(realpath -m "${1:-out/shared-contention}")
mkdir -p "$out"/{before,after}
old=$(mktemp -d)
trap 'rm -rf "$old"' EXIT
git -C "$new" archive b9c39b1157d4d415c779ecfaa0fefe7edddb4899 core/src/main/java | tar xf - -C "$old"
bash fetch.sh
adapters=(ratebraid-direct ratebraid-shared)
for rev in before after; do
    src=$old
    if [[ $rev == after ]]; then src=$new; fi
    RB_ROOT="$src" bash build.sh full
    cp -R out/classes "$old/$rev"
    java -m jdk.compiler/com.sun.tools.javac.Main -cp "$old/$rev" -d "$old/$rev" "$here"/*.java
    for script in study run; do
        sed "s|out/classes:|$old/$rev:|" "$script.sh" > "$old/$rev/$script.sh"
    done
done
for event in Contention Focus; do
    for label in before-1 after-1 after-2 before-2; do
        rev=${label%-*}
        java -Xms1g -Xmx1g -cp "$old/$rev:out/lib/*" "bench.$event" "${adapters[@]}" \
            > "$out/$rev/${event,,}-${label#*-}.csv"
    done
done
for r in 1 2 3 4 5; do
    order='before after'
    pair=ratebraid-direct,ratebraid-shared
    if (( r % 2 == 0 )); then
        order='after before'
        pair=ratebraid-shared,ratebraid-direct
    fi
    for rev in $order; do
        bash "$old/$rev/run.sh" paced churn,flash,hot-route,returning,stock "$pair" > "$out/$rev/paced-$r.csv"
    done
done
for rev in before after; do
    cp="$old/$rev:out/lib/*"
    for a in "${adapters[@]}"; do
        if [[ $rev == after && $a == ratebraid-direct ]]; then continue; fi
        java -Xmx1g -cp "$cp" bench.RecordBurst "$a" "$out/$rev/$a.jfr" > "$out/$rev/$a-profile.txt"
    done
    java -Xmx900m -cp "$cp" bench.Tests "${adapters[@]}"
    java -Xmx900m -cp "$cp" bench.Conformance "${adapters[@]}" > "$out/$rev/histories.csv"
    for a in "${adapters[@]}"; do
        BENCH_MAIN=bench.Comparison _JAVA_OPTIONS=-XX:ActiveProcessorCount=2 \
            bash "$old/$rev/study.sh" 5 "$a" > "$out/$rev/${a#ratebraid-}.csv"
    done
done
(cd "$out"; java -cp "$old/after" bench.Samples before/ratebraid-{direct,shared}.jfr \
    after/ratebraid-shared.jfr > samples.csv)
bash "$here/paired.sh" "$old" "$new" "$out"
PYTHONPATH=. python3 "$here/check.py" "$out"
