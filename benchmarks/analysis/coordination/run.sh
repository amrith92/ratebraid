#!/usr/bin/env bash
# Run the three builds separately. Never patch a working tree.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(git -C "$here" rev-parse --show-toplevel)
: "${DEPS:?Set an absolute classpath as documented in README.md}"
case "${1:-}" in base|carry|reset) kind=$1;; *) echo 'Expected base, carry or reset' >&2; exit 2;; esac
root=$(realpath "${2:?Create a scratch output directory first}")
D=$root/$kind
mkdir "$D"
mkdir "$D"/{src,classes,traffic,jmh}
git -C "$repo" archive HEAD | tar -xf - -C "$D/src"
cd "$D/src"
if [[ $kind != base ]]; then
    git init -q
    git apply "$here/$kind.patch"
fi
CP="$D/classes:$DEPS"
find core/src/main/java api/src/main/java core/src/test/java api/src/test/java -name '*.java' > "$D/sources"
java -m jdk.compiler/com.sun.tools.javac.Main -source 17 -target 17 -proc:none -cp "$DEPS" -d "$D/classes" @"$D/sources" \
    "$here/MoreTraces.java" "$here/Surprise.java" benchmarks/src/jmh/java/io/ratebraid/core/MigratingEscrowBenchmark.java
run() {
    java -Xmx512m -cp "$CP" -Dratebraid.recurrent=$([[ $kind != base ]] && echo true || echo false) "$@"
}
for group in new hold; do
    dir="$D/$group"
    mkdir "$dir"
    run -Dratebraid.boundTraces="$dir/traces" -Dratebraid.holdout=$([[ $group == hold ]] && echo true || echo false) \
        io.ratebraid.core.LocalEscrowExperiment "$dir/replay.csv" "$dir/migration.csv"
done
run -Dratebraid.boundTraces="$D/extra/traces" io.ratebraid.core.MoreTraces
run io.ratebraid.core.Surprise > "$D/surprise.csv"
# Keep the failed reset experiment's evidence, then propagate its exit status.
status=0
run -Dratebraid.boundTraces="$D/traffic/traces" io.ratebraid.core.TrafficShapeExperiment \
    --full "$D/traffic/traffic.csv" > "$D/traffic.log" || status=$?
if [[ $kind == base ]]; then
    cp "$here"/{floor.cpp,schedule.cpp,verify.py,controls.py,rebuild.sh} "$D/"
    bash "$D/rebuild.sh"
else
    OPENBLAS_NUM_THREADS=1 python3 "$here/evaluate.py" "$root/base" "$D" | tee "$D/results.log"
    if [[ ${TIMING:-0} == 1 ]]; then
        find benchmarks/src/jmh/java -name '*.java' > "$D/benchmarks"
        java --add-modules jdk.unsupported -m jdk.compiler/com.sun.tools.javac.Main -source 17 -target 17 -cp "$CP" -processor org.openjdk.jmh.generators.BenchmarkProcessor \
            -d "$D/jmh" @"$D/benchmarks"
        source "$here/timing.sh"
    fi
fi
exit "$status"
