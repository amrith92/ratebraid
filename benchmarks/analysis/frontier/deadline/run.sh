#!/usr/bin/env bash
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "$here/../../../.." && pwd)
work=${WORK:?set WORK to a new directory}
mkdir -p "$work"/{bin,raw,checks}
cd "$work"
bench="$repo/benchmarks/analysis/placement/bench"
cp "$bench/dependencies.sha256" .
bash "$bench/fetch.sh"
find "$repo"/{api,core}/src/main/java -name '*.java' >sources
java -m jdk.compiler/com.sun.tools.javac.Main -proc:none -cp "$(printf '%s:' lib/*.jar)" \
    -d bin @sources "$here"/../Scale.java "$here"/*.java "$here"/../ceiling/incident/{AuditTrial,RenewalTrial}.java
jvm=(java -ea -XX:-UsePerfData -XX:+UseSerialGC -Xms2g -Xmx4g -Xmn96m -cp 'bin:lib/*')
queue() {
    local name=$1 fork
    shift
    for fork in "$@"; do
        taskset -c "${CPUS:-6-8}" "${jvm[@]}" -Dfork="$fork" -Dcross="$([[ $name == cross ]] && echo true || echo false)" \
            ScheduledTrial >raw/"$name-$fork.csv" 2>checks/"$name-$fork.log"
    done
}
queue block 3 6 1 4 7 2 5 0
queue cross 0 5 2 7 4 1 6 3
taskset -c "${RENEW_CPUS:-0-3}" "${jvm[@]}" LongRun >raw/ten.csv 2>checks/ten.log
taskset -c "${RENEW_CPUS:-0-3}" "${jvm[@]}" -Dswap=true -Ddays=4 LongRun >raw/swap.csv 2>checks/swap.log
taskset -c "${RENEW_CPUS:-0-3}" "${jvm[@]}" -DgraceOnly=true -Ddays=2 LongRun >raw/grace.csv 2>checks/grace.log
for grace in 1000000 1000001; do
    taskset -c "${RENEW_CPUS:-0-3}" "${jvm[@]}" -DgraceOnly=true -Ddays=2 -DlagNanos=1000000 \
        -DgraceNanos="$grace" LongRun >"raw/lag-$grace.csv" 2>"checks/lag-$grace.log"
done
taskset -c "${RENEW_CPUS:-0-3}" "${jvm[@]}" -Dheld=16 RenewalTrial >raw/headroom.csv 2>checks/headroom.log
java -ea -Xmx200m -cp 'bin:lib/*' -Dcompare=true AuditTrial >raw/quality.csv
python3 -B "$here/summarize.py" .
