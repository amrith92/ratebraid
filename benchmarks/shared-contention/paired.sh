#!/usr/bin/env bash
# Run in a prepared Admission Bench checkout. Only temporary copies use deterministic salts.
set -euo pipefail
old=$(realpath "$1")
new=$(realpath "$2")
out=$(realpath "$3")
temp=$(mktemp -d)
trap 'rm -rf "$temp"' EXIT
for rev in before after; do
    src=$old
    if [[ $rev == after ]]; then src=$new; fi
    cp -R "$src/core/src/main/java" "$temp/$rev"
    base=$temp/$rev/io/ratebraid/core
    sed -i 's/ThreadLocalRandom.current().nextLong()/io.ratebraid.core.BenchSalts.next()/g' "$base"/*.java
    cat > "$base/BenchSalts.java" <<'JAVA'
package io.ratebraid.core;
final class BenchSalts {
    private static final java.util.Random RNG = new java.util.Random(241223L);
    static long next() { return RNG.nextLong(); }
}
JAVA
    find "$temp/$rev" -name '*.java' > "$temp/files"
    java -m jdk.compiler/com.sun.tools.javac.Main -cp out/lib/snakeyaml-2.2.jar \
        -d "$temp/classes-$rev" @"$temp/files"
    sed "s|out/classes:|$temp/classes-$rev:out/classes:|" study.sh > "$temp/one.sh"
    BENCH_MAIN=bench.Comparison bash "$temp/one.sh" 2 ratebraid-shared > "$out/$rev/paired.csv"
done
cmp "$out/before/paired.csv" "$out/after/paired.csv"
