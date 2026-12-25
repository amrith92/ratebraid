#!/usr/bin/env bash
# After ../matrix.sh. The trusted agent is supplied by the operator.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
out="$here/../out"
agent=$(realpath "$1")
matrix=$(realpath "$2")
dest=$(realpath -m "$3")
mkdir "$dest"
cp="$dest:$agent:$out/classes:$out/ab/out/lib/snakeyaml-2.2.jar"
javac_cmd=(java -XX:TieredStopAtLevel=1 -m jdk.compiler/com.sun.tools.javac.Main)
"${javac_cmd[@]}" -d "$dest" -cp "$matrix/tuned/classes:$cp" "$here/Hot.java"
for arm in baseline tuned; do
    for shape in churn returning; do
        java -Xmx2g -javaagent:"$agent" --enable-native-access=ALL-UNNAMED \
            -cp "$matrix/$arm/classes:$cp" bench.Hot "$shape" "$dest/$arm-$shape" 60 | tee "$dest/$arm-$shape.log"
    done
done
# Isolate work counters from timing measurements and from deployed classes.
for arm in baseline tuned; do
    path=$matrix/$arm
    d=$dest/count-$arm
    mkdir "$d"
    src="$path/src/io/ratebraid/core"
    echo 'package io.ratebraid.core; public class CountVisits { public static final long[] totals = new long[4]; }' > "$d/CountVisits.java"
    sed -e '/int lookup(long key) {/a\        CountVisits.totals[0]++;' \
        -e '/int lookup(long key) {/,/^    }/ { /while (link != 0) {/a\            CountVisits.totals[1]++;
        }' -e '/if (++length == MAX_CHAIN)/i\            CountVisits.totals[2]++;' \
        -e '/int base = pool.borrow()/i\            CountVisits.totals[3]++;' \
        "$src/SegmentedExactTier.java" > "$d/SegmentedExactTier.java"
    "${javac_cmd[@]}" -cp "$path/classes:$cp" -d "$d" "$d"/*.java "$here/Count.java"
    label=before
    if [[ $arm = tuned ]];then label=after;fi
    java -cp "$d:$path/classes:$cp" bench.Count "$label" >"$d/visits.csv"
done
