#!/usr/bin/env bash
set -euo pipefail
jar=$(realpath "$1")
here=$(cd "$(dirname "$0")" && pwd)
out="${2:-$here/../evidence/pool}"
mkdir -p "$out"
out=$(realpath "$out")
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
cd "$here"
java -XX:+UseParallelGC -Xmx1g -cp "$jar" tlc2.TLC -workers 2 -metadir "$tmp/safe" \
    -config Pool.cfg Pool.tla > "$out/Pool.log" 2>&1
grep -F 'Model checking completed. No error has been found.' "$out/Pool.log"
grep -F '0 states left on queue' "$out/Pool.log"
for pair in 'PoolBrokenRelease Conservation' 'PoolBrokenOwnership Isolation'; do
    read -r config invariant <<< "$pair"
    if java -XX:+UseParallelGC -Xmx1g -cp "$jar" tlc2.TLC -workers 2 -metadir "$tmp/$config" \
        -config "$config.cfg" Pool.tla > "$out/$config.log" 2>&1; then
        echo "$config unexpectedly passed" >&2
        exit 1
    fi
    grep -F "Error: Invariant $invariant is violated." "$out/$config.log"
done
