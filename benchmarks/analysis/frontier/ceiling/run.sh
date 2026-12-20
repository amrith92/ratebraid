#!/usr/bin/env bash
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "$here/../../../.." && pwd)
work=${WORK:?set WORK to a new writable directory}
mkdir -p "$work"/{bin,raw,checks}
cd "$work"
cp "$here"/../../placement/bench/dependencies.sha256 .
bash "$here"/../../placement/bench/fetch.sh
find "$repo"/{api,core}/src/main/java -name '*.java' > sources
java -m jdk.compiler/com.sun.tools.javac.Main -proc:none -cp "$(printf '%s:' lib/*.jar)" \
    -d bin @sources "$here"/../Scale.java "$here"/*.java
python3 -B "$here/check.py" | tee checks/calculator.log
jvm=(java -ea -XX:-UsePerfData -XX:+UseSerialGC -Xms200m -Xmx4g -Xmn96m -cp 'bin:lib/*')
taskset -c "${CORE:-2}" "${jvm[@]}" Quality >raw/quality.csv 2>checks/quality.log
taskset -c "${CORE:-2}" "${jvm[@]}" Pacing >raw/pacing.csv 2>checks/pacing.log
cp /proc/stat checks/before.txt
taskset -c "${CPUS:-0-2}" "${jvm[@]}" QueueTrial >raw/queue.csv 2>checks/queue.log
cp /proc/stat checks/after.txt
taskset -c "${CPUS:-0-2}" "${jvm[@]}" -Dsoak=true QueueTrial >raw/soak.csv 2>checks/soak.log
taskset -c "${CPUS:-0-2}" "${jvm[@]}" -Dsoak=true -DservicePeriod=1800000 QueueTrial \
    >raw/horizon.csv 2>checks/horizon.log
taskset -c "${CPUS:-0-2}" "${jvm[@]}" -Dsoak=true -DservicePeriod=1400100 QueueTrial >raw/boundary.csv 2>checks/boundary.log
python3 "$here/analyze.py" . | tee checks/summary.log
