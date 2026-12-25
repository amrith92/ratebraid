#!/usr/bin/env bash
set -euo pipefail
kit=$(cd "$(dirname "$0")" && pwd)
out="$kit/out"
dest=$(realpath -m "$1")
mkdir "$dest"
cd "$out/ab"
cp="$out/classes:$PWD/out/lib/snakeyaml-2.2.jar"
java -cp "$out/tuned/classes:$cp" bench.Tests ratebraid-combined
java -cp "$out/tuned/classes:$cp" bench.Conformance ratebraid-combined > "$dest/histories.csv"
python3 -c 'import audit,sys; audit.histories(sys.argv[1],["ratebraid-combined"])' "$dest/histories.csv"
for arm in baseline tuned; do
    java -Xmx2g -cp "$out/$arm/classes:$cp" bench.Pressure "$dest/$arm.jfr"
    java -cp "$cp" Report "$dest/$arm.jfr" > "$dest/$arm-profile.csv"
done
