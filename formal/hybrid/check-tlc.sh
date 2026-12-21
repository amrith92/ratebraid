#!/usr/bin/env bash
set -euo pipefail
jar=$(realpath "$1")
here=$(cd "$(dirname "$0")" && pwd)
out="${2:-$here/../evidence/hybrid}"
mkdir -p "$out"
out=$(realpath "$out")
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
cd "$here"
java -XX:+UseParallelGC -Xmx1g -cp "$jar" tlc2.TLC -workers 2 -metadir "$tmp/good" -config Hybrid.cfg Hybrid.tla > "$out/tlc.log" 2>&1
grep -F 'Model checking completed. No error has been found.' "$out/tlc.log"
grep -F '0 states left on queue' "$out/tlc.log"
if java -XX:+UseParallelGC -Xmx1g -cp "$jar" tlc2.TLC -workers 1 -metadir "$tmp/broken" -config HybridBroken.cfg Hybrid.tla > "$out/tlc-broken.log" 2>&1; then
    echo 'Broken spill unexpectedly accepted' >&2; exit 1
fi
grep -F 'Error: Invariant Conservation is violated.' "$out/tlc-broken.log"
java -XX:+UseParallelGC -Xmx1g -cp "$jar" tlc2.TLC -workers 2 -metadir "$tmp/relocate" -config Relocation.cfg Relocation.tla > "$out/relocation-tlc.log" 2>&1
grep -F 'Model checking completed. No error has been found.' "$out/relocation-tlc.log"
grep -F '0 states left on queue' "$out/relocation-tlc.log"
if java -XX:+UseParallelGC -Xmx1g -cp "$jar" tlc2.TLC -workers 1 -metadir "$tmp/broken-move" -config RelocationBroken.cfg Relocation.tla > "$out/relocation-broken.log" 2>&1; then
    echo 'Broken relocation unexpectedly accepted' >&2
    exit 1
fi
grep -F 'Error: Invariant Conservation is violated.' "$out/relocation-broken.log"
