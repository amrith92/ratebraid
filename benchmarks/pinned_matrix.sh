#!/usr/bin/env bash
# On a reserved idle Linux host, from a clean checkout of the candidate.
set -euo pipefail
out=${1:?expected new output path}
cores=${2:?expected eight comma-separated logical CPU IDs}
mkdir "$out"
git rev-parse HEAD >"$out/commit.txt"
git diff --exit-code HEAD -- api core gateway benchmarks >"$out/dirty.diff"
lscpu >"$out/lscpu.txt"
java -version 2>"$out/java.txt"
python3 - "$cores" >"$out/placement.txt" <<'PY'
import os, sys
from pathlib import Path
cores = [int(c) for c in sys.argv[1].split(',')]
if len(cores) != 8 or not set(cores) <= os.sched_getaffinity(0):
    raise SystemExit('need eight available logical CPUs')
locations = []
for cpu in cores:
    topology = Path(f'/sys/devices/system/cpu/cpu{cpu}/topology')
    package, core = [int((topology/name).read_text()) for name in ('physical_package_id', 'core_id')]
    print(cpu, package, core)
    locations.append((package, core))
if len(set(locations)) != 8 or len({p for p, _ in locations}) != 1:
    raise SystemExit('select one thread from each of eight distinct cores on one socket')
PY
./gradlew --no-daemon :benchmarks:jmhJar :api:test :gateway:test
jars=(benchmarks/build/libs/*-jmh.jar)
test "${#jars[@]}" = 1
sha256sum "${jars[0]}" >"$out/jar.sha256"
for n in 4 8; do
    selected=$(cut -d, -f1-"$n" <<<"$cores")
    dest="$out/atomic$n"
    taskset -c "$selected" python3 benchmarks/pinned_contention.py "${jars[0]}" "$dest" "$n" \
        | tee "$out/atomic$n.log"
    taskset -c "$selected" java -jar "${jars[0]}" '.*CompetitiveRefillBenchmark.admission$' \
        -t "$n" -bm thrpt -tu s -f 5 -wi 2 -i 3 -w 500ms -r 500ms -prof gc -foe true \
        -jvmArgsAppend '-Xms512m -Xmx512m -XX:+UseSerialGC' \
        -rf json -rff "$dest/refill.json" >"$dest/refill.log"
done
taskset -c "$cores" ./gradlew --no-daemon :gateway:gatewayTrial
python3 gateway/report.py gateway/build/trial | tee "$out/gateway.csv"
mkdir "$out/http"
cp gateway/build/trial/*.csv "$out/http/"
